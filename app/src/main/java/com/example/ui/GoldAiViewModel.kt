package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.ForecastRepository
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
import com.example.domain.engine.ForecastStateManager
import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.PaperTradeLifecycleEngine
import com.example.domain.engine.ProactiveScenarioPlanner
import com.example.domain.engine.ScalpingBacktester
import com.example.domain.engine.ScalpingEngineConfig
import com.example.domain.engine.SignalStateManager
import com.example.domain.engine.SmcStructureAnalyzer
import com.example.domain.engine.WalkForwardForecastReport
import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DevelopingSetup
import com.example.domain.model.DrawingToolType
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.FeedFreshness
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.PaperScreenshotEventType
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
import com.example.ui.chart.ChartScreenshotRenderer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    val isProactiveScanning: Boolean = false,
    val lastAnalysisCompletedMs: Long? = null,
    val errorMessage: String? = null,
    val activeTool: DrawingToolType = DrawingToolType.SELECT,
    val selectedDrawingId: String? = null,
    val showManualDrawings: Boolean = true,
    val isSignalBoxVisibleOnChart: Boolean = true,
    val isFullScreenChart: Boolean = false,
    val positionBoxPresentations: Map<String, PositionBoxPresentation> = emptyMap(),
    val selectedPositionBoxSignalId: String? = null,
    val forecastValidationReport: WalkForwardForecastReport? = null,
    val isRunningForecastValidation: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class GoldAiViewModel(application: Application) : AndroidViewModel(application) {

    private val database = GoldAiDatabase.getInstance(application)
    private val journalBackupFile = File(application.filesDir, "journal_permanent_store.json")
    private val journalRepo = JournalRepository(
        journalDao = database.journalDao(),
        drawingDao = database.chartDrawingDao(),
        backupFile = journalBackupFile
    )
    private val forecastRepo = ForecastRepository(database.forecastDao())
    private val settingsRepo = SettingsRepository(application)
    private val marketRepo = MarketDataRepository()
    private val signalStateManager = SignalStateManager()
    private val forecastStateManager = ForecastStateManager()

    private val _uiState = MutableStateFlow(TerminalUiState())
    val uiState: StateFlow<TerminalUiState> = _uiState.asStateFlow()

    private val _isJournalLoaded = MutableStateFlow(false)
    val isJournalLoaded: StateFlow<Boolean> = _isJournalLoaded.asStateFlow()

    private val _journalUiError = MutableStateFlow<String?>(null)
    val journalStorageError: StateFlow<String?> = combine(
        journalRepo.storageError,
        _journalUiError
    ) { repoErr, uiErr ->
        uiErr ?: repoErr
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = null
    )

    val settings: StateFlow<TerminalSettings> = settingsRepo.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = TerminalSettings()
    )

    val journalEntries: StateFlow<List<JournalEntry>> = journalRepo.allJournalEntries
        .onEach { _isJournalLoaded.value = true }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    private val _reportPeriod = MutableStateFlow(ReportPeriod.ALL)
    val reportPeriod: StateFlow<ReportPeriod> = _reportPeriod.asStateFlow()

    val performanceStats: StateFlow<PerformanceStats> = combine(journalEntries, _reportPeriod) { entries, period ->
        JournalAnalyticsCalculator.computeStats(entries, period)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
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
    private var proactiveScanJob: Job? = null
    private var dailyCacheBySymbol = mutableMapOf<String, List<Candle>>()
    private val lastScanned1mBucketBySymbol = mutableMapOf<String, Long>()
    private val lastProactiveScanWallMsBySymbol = mutableMapOf<String, Long>()
    private val lastSeen1mBucketBySymbol = mutableMapOf<String, Long>()
    private val cachedM1CandlesBySymbol = ConcurrentHashMap<String, List<Candle>>()
    private val capturedScreenshotKeys = ConcurrentHashMap.newKeySet<String>()
    private val deletedSignalIds = ConcurrentHashMap.newKeySet<String>()

    // Single Source of Truth locks for the active symbol session
    private var activeProviderId: String? = null
    private var activeInstrumentCode: String? = null
    private var activeTickGuard: TickStreamGuard? = null

    init {
        viewModelScope.launch {
            try {
                // Recover from durable mirror if SQLite DB was reset/wiped externally
                journalRepo.ensureInitializedAndRecover().onFailure { err ->
                    _journalUiError.value = "Journal storage recovery warning: ${err.message ?: "check local storage"}"
                }

                // Seed screenshot dedupe keys and restore CONDITIONAL / ENTRY_TRIGGERED / open paper trades from Room DB
                val restorableEntries = runCatching { journalRepo.getRestorableLifecycleSignalsOnce() }
                    .onFailure { err ->
                        _journalUiError.value = "Unable to restore active trades: ${err.message ?: "storage error"}"
                    }
                    .getOrDefault(emptyList())
                _isJournalLoaded.value = true

                restorableEntries.forEach { entry ->
                    val sigKey = entry.signalId ?: entry.id
                    entry.screenshots.forEach { shot ->
                        capturedScreenshotKeys.add("${sigKey}_${shot.eventType.name}")
                    }
                }
                val restoredSignals = restorableEntries.mapNotNull { PaperTradeLifecycleEngine.toRestorableTradeSignal(it) }
                if (restoredSignals.isNotEmpty()) {
                    signalStateManager.restoreSignals(restoredSignals)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _isJournalLoaded.value = true
                _journalUiError.value = "Failed to load saved journal records: ${e.message ?: "storage error"}"
            }

            val saved = runCatching { settingsRepo.settingsFlow.first() }.getOrElse { TerminalSettings() }
            signalStateManager.moveSlToBreakevenAfterTp1 = saved.moveSlToBeAfterTp1
            val sym = SupportedMarkets.find(saved.selectedSymbol)
            val tf = Timeframe.fromCode(saved.selectedTimeframe)
            val persistedForecasts = runCatching { forecastRepo.getRecentForecastsOnce(sym.symbol) }.getOrElse { emptyList() }
            if (persistedForecasts.isNotEmpty()) {
                forecastStateManager.restoreHistory(sym.symbol, persistedForecasts)
            }
            val restoredActive = signalStateManager.getLockedSignal(sym.symbol)
            val restoredForecast = forecastStateManager.getActiveForecast(sym.symbol)
            val restoredFcHistory = forecastStateManager.getHistory(sym.symbol)
            _uiState.update {
                it.copy(
                    selectedSymbol = sym,
                    selectedTimeframe = tf,
                    isSignalBoxVisibleOnChart = saved.showSignalPositionBox,
                    signalResult = if (restoredActive != null || restoredForecast != null) {
                        SignalEngineResult(
                            activeSignal = restoredActive,
                            developingSetup = null,
                            m15Analysis = null,
                            m5Analysis = null,
                            m3Analysis = null,
                            m1Analysis = null,
                            evaluatedAtMs = restoredActive?.createdAtMs ?: restoredForecast?.createdAtMs ?: System.currentTimeMillis(),
                            marketForecast = restoredForecast,
                            forecastHistory = restoredFcHistory
                        )
                    } else it.signalResult
                )
            }
            loadMarketAndStartStreams(sym, tf, triggerAnalysis = true)
        }
        viewModelScope.launch {
            settings.collect { s ->
                signalStateManager.moveSlToBreakevenAfterTp1 = s.moveSlToBeAfterTp1
            }
        }
        viewModelScope.launch {
            settingsRepo.positionBoxOverridesFlow.collect { overrides ->
                _uiState.update { it.copy(positionBoxPresentations = overrides) }
            }
        }
        startFreshnessWatchdog()
        startOpenPaperTradesMonitor()
    }

    fun selectSymbol(symbol: MarketSymbol) {
        if (_uiState.value.selectedSymbol.symbol == symbol.symbol) return
        proactiveScanJob?.cancel()
        activeProviderId = null
        activeInstrumentCode = null
        activeTickGuard = null
        lastSeen1mBucketBySymbol.remove(symbol.symbol)
        viewModelScope.launch { settingsRepo.updateSelectedSymbol(symbol.symbol) }
        _uiState.update {
            val lockedSig = signalStateManager.getLockedSignal(symbol.symbol)
            val lockedFc = forecastStateManager.getActiveForecast(symbol.symbol)
            it.copy(
                selectedSymbol = symbol,
                candles = emptyList(),
                ticker = null,
                chartAnalysis = null,
                signalResult = if (lockedSig != null || lockedFc != null) {
                    SignalEngineResult(
                        activeSignal = lockedSig,
                        developingSetup = null,
                        m15Analysis = null,
                        m5Analysis = null,
                        m3Analysis = null,
                        m1Analysis = null,
                        evaluatedAtMs = lockedSig?.createdAtMs ?: lockedFc?.createdAtMs ?: System.currentTimeMillis(),
                        marketForecast = lockedFc,
                        forecastHistory = forecastStateManager.getHistory(symbol.symbol)
                    )
                } else null,
                selectedDrawingId = null,
                selectedPositionBoxSignalId = null,
                forecastValidationReport = null,
                errorMessage = null
            )
        }
        viewModelScope.launch {
            val persisted = runCatching { forecastRepo.getRecentForecastsOnce(symbol.symbol) }.getOrElse { emptyList() }
            if (persisted.isNotEmpty() && _uiState.value.selectedSymbol.symbol == symbol.symbol) {
                forecastStateManager.restoreHistory(symbol.symbol, persisted)
                _uiState.update { st ->
                    val cur = st.signalResult
                    if (cur != null && cur.forecastHistory.isEmpty()) {
                        st.copy(
                            signalResult = cur.copy(
                                marketForecast = cur.marketForecast ?: forecastStateManager.getActiveForecast(symbol.symbol),
                                forecastHistory = forecastStateManager.getHistory(symbol.symbol)
                            )
                        )
                    } else st
                }
            }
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
        val shouldScan = timeframe in setOf(Timeframe.M1, Timeframe.M3, Timeframe.M5)
        loadMarketAndStartStreams(_uiState.value.selectedSymbol, timeframe, triggerAnalysis = shouldScan)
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

                signalStateManager.setFeedHealth(
                    symbol = symbol.symbol,
                    isConnected = true,
                    isStale = false,
                    reason = null,
                    nowMs = System.currentTimeMillis()
                )
                val lockedBeforeSnap = signalStateManager.getLockedSignal(symbol.symbol)
                val reconciledSnapshotSig = if (lockedBeforeSnap != null &&
                    !lockedBeforeSnap.status.isTerminalOutcome &&
                    timeframe == Timeframe.M1 &&
                    snap.candles.isNotEmpty()
                ) {
                    val afterRefMs = maxOf(
                        lockedBeforeSnap.createdAtMs,
                        lockedBeforeSnap.lastFeedTimestampMs ?: 0L,
                        lockedBeforeSnap.entryActivatedAtMs ?: 0L
                    )
                    var cur = lockedBeforeSnap
                    val replayNowMs = System.currentTimeMillis()
                    snap.candles
                        .filter { it.isClosed && it.closeTimeMs > afterRefMs }
                        .forEach { m1Bar ->
                            cur = signalStateManager.processExecutionCandle(
                                symbol = symbol.symbol,
                                candle = m1Bar,
                                timeframe = Timeframe.M1,
                                nowMs = replayNowMs
                            ) ?: cur
                        }
                    syncSignalLifecycleToJournal(cur, lockedBeforeSnap)
                    cur
                } else {
                    lockedBeforeSnap
                }

                val chartSmc = SmcStructureAnalyzer.analyzeTimeframe(timeframe, snap.candles, daily)
                _uiState.update {
                    val updatedSigRes = if (it.signalResult != null && reconciledSnapshotSig != null) {
                        it.signalResult.copy(activeSignal = reconciledSnapshotSig)
                    } else {
                        it.signalResult
                    }
                    it.copy(
                        candles = snap.candles,
                        ticker = snap.ticker,
                        feedMeta = snap.meta,
                        historicalDiagnostics = snap.diagnostics,
                        chartAnalysis = chartSmc,
                        signalResult = updatedSigRes,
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
                                        if (timeframe == Timeframe.M1) {
                                            cachedM1CandlesBySymbol[symbol.symbol] = updatedCandles
                                        }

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

                                        val liveNowMs = System.currentTimeMillis()
                                        signalStateManager.setFeedHealth(
                                            symbol = symbol.symbol,
                                            isConnected = true,
                                            isStale = false,
                                            reason = null,
                                            nowMs = liveNowMs
                                        )
                                        val prevLocked = signalStateManager.getLockedSignal(symbol.symbol)
                                        val updatedLocked = if (isQuoteTick) {
                                            signalStateManager.processTick(
                                                symbol = symbol.symbol,
                                                tick = MarketExecutionTick(
                                                    timestampMs = validation.timestampMs,
                                                    price = validation.normalizedPrice,
                                                    bid = validation.bid,
                                                    ask = validation.ask
                                                ),
                                                nowMs = liveNowMs
                                            )
                                        } else if (timeframe == Timeframe.M1) {
                                            signalStateManager.processExecutionCandle(
                                                symbol = symbol.symbol,
                                                candle = validation.candle,
                                                timeframe = Timeframe.M1,
                                                nowMs = liveNowMs
                                            )
                                        } else {
                                            // Non-1M chart candle must NEVER trigger SL/TP; 1M executionM1Job handles it
                                            prevLocked
                                        }
                                        syncSignalLifecycleToJournal(updatedLocked, prevLocked)

                                        val prevForecast = forecastStateManager.getActiveForecast(symbol.symbol)
                                        val updatedForecast = forecastStateManager.monitorWithLiveTick(
                                            symbol = symbol.symbol,
                                            livePrice = validation.normalizedPrice,
                                            nowMs = validation.timestampMs
                                        )
                                        if (updatedForecast != null && updatedForecast != prevForecast) {
                                            viewModelScope.launch { runCatching { forecastRepo.saveForecast(updatedForecast) } }
                                        }

                                        val curSigRes = _uiState.value.signalResult
                                        val syncedSigRes = if (curSigRes != null) {
                                            val withLocked = curSigRes.copy(
                                                activeSignal = updatedLocked ?: curSigRes.activeSignal,
                                                marketForecast = updatedForecast ?: curSigRes.marketForecast,
                                                forecastHistory = forecastStateManager.getHistory(symbol.symbol).ifEmpty { curSigRes.forecastHistory }
                                            )
                                            // O(1) live-tick monitoring of prepared scenarios (no heavy full history rescan on ticks)
                                            ProactiveScenarioPlanner.monitorWithLiveTick(
                                                result = withLocked,
                                                livePrice = validation.normalizedPrice,
                                                bid = validation.bid,
                                                ask = validation.ask,
                                                nowMs = validation.timestampMs
                                            )
                                        } else null

                                        val current1mBucket = (validation.timestampMs / 60_000L) * 60_000L
                                        val prev1mBucket = lastSeen1mBucketBySymbol[symbol.symbol]
                                        lastSeen1mBucketBySymbol[symbol.symbol] = current1mBucket
                                        val closed1mBarBucket: Long? = when {
                                            timeframe == Timeframe.M1 && validation.candle.isClosed -> validation.candle.openTimeMs
                                            timeframe == Timeframe.M1 && bucketChanged && prevCandles.isNotEmpty() -> prevCandles.last().openTimeMs
                                            isQuoteTick && prev1mBucket != null && current1mBucket > prev1mBucket -> prev1mBucket
                                            else -> null
                                        }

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
                                                signalResult = syncedSigRes
                                            )
                                        }

                                        if (closed1mBarBucket != null) {
                                            scheduleProactiveClosedBarScan(symbol, closed1mBarBucket)
                                        } else {
                                            val enteredZoneNow = (curSigRes?.scannerState != syncedSigRes?.scannerState) &&
                                                (syncedSigRes?.scannerState == com.example.domain.model.ProactiveSetupState.WAITING_FOR_TRIGGER)
                                            if (enteredZoneNow) {
                                                scheduleProactiveClosedBarScan(symbol, current1mBucket)
                                            }
                                        }
                                    }
                                }

                                is LiveFeedEvent.ConnectionLost -> {
                                    // Preserve last valid price & timestamp; mark DISCONNECTED; pause trigger checks safely
                                    val pausedSig = signalStateManager.setFeedHealth(
                                        symbol = symbol.symbol,
                                        isConnected = false,
                                        isStale = false,
                                        reason = event.reason,
                                        nowMs = System.currentTimeMillis()
                                    )
                                    _uiState.update {
                                        val curRes = it.signalResult
                                        it.copy(
                                            feedMeta = it.feedMeta.copy(
                                                freshness = FeedFreshness.DISCONNECTED,
                                                isWebSocketConnected = false,
                                                statusNote = event.reason
                                            ),
                                            signalResult = if (pausedSig != null && curRes != null) curRes.copy(activeSignal = pausedSig) else curRes
                                        )
                                    }
                                }
                            }
                        }
                    } catch (_: CancellationException) {
                        // Expected on symbol/timeframe change
                    } catch (e: Exception) {
                        val reason = e.message ?: "Live stream disconnected"
                        val pausedSig = signalStateManager.setFeedHealth(
                            symbol = symbol.symbol,
                            isConnected = false,
                            isStale = false,
                            reason = reason,
                            nowMs = System.currentTimeMillis()
                        )
                        _uiState.update {
                            val curRes = it.signalResult
                            it.copy(
                                feedMeta = it.feedMeta.copy(
                                    freshness = FeedFreshness.DISCONNECTED,
                                    isWebSocketConnected = false,
                                    statusNote = reason
                                ),
                                signalResult = if (pausedSig != null && curRes != null) curRes.copy(activeSignal = pausedSig) else curRes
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
                                        val prevM1 = cachedM1CandlesBySymbol[symbol.symbol].orEmpty()
                                        cachedM1CandlesBySymbol[symbol.symbol] = CandleUtils.upsertSingleCandle(prevM1, m1Validation.candle, 1000)
                                        val execNowMs = System.currentTimeMillis()
                                        signalStateManager.setFeedHealth(
                                            symbol = symbol.symbol,
                                            isConnected = true,
                                            isStale = false,
                                            reason = null,
                                            nowMs = execNowMs
                                        )
                                        val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
                                        val nextSig = signalStateManager.processExecutionCandle(
                                            symbol = symbol.symbol,
                                            candle = m1Validation.candle,
                                            timeframe = Timeframe.M1,
                                            nowMs = execNowMs
                                        )
                                        syncSignalLifecycleToJournal(nextSig, prevSig)
                                        val prevFc = forecastStateManager.getActiveForecast(symbol.symbol)
                                        val nextFc = forecastStateManager.monitorWithLiveTick(
                                            symbol = symbol.symbol,
                                            livePrice = m1Validation.normalizedPrice,
                                            nowMs = m1Validation.timestampMs
                                        )
                                        if (nextFc != null && nextFc != prevFc) {
                                            viewModelScope.launch { runCatching { forecastRepo.saveForecast(nextFc) } }
                                        }
                                        val curRes = _uiState.value.signalResult
                                        if (curRes != null) {
                                            val withLocked = curRes.copy(
                                                activeSignal = nextSig ?: curRes.activeSignal,
                                                marketForecast = nextFc ?: curRes.marketForecast,
                                                forecastHistory = forecastStateManager.getHistory(symbol.symbol).ifEmpty { curRes.forecastHistory }
                                            )
                                            val monitored = ProactiveScenarioPlanner.monitorWithLiveTick(
                                                result = withLocked,
                                                livePrice = m1Validation.normalizedPrice,
                                                bid = m1Validation.bid,
                                                ask = m1Validation.ask,
                                                nowMs = m1Validation.timestampMs
                                            )
                                            if (monitored != curRes || nextSig != prevSig) {
                                                _uiState.update { it.copy(signalResult = monitored) }
                                            }
                                        }
                                        val curM1Bucket = m1Validation.candle.openTimeMs
                                        val prevSeenM1 = lastSeen1mBucketBySymbol[symbol.symbol]
                                        lastSeen1mBucketBySymbol[symbol.symbol] = curM1Bucket
                                        val closedM1Open = when {
                                            m1Validation.candle.isClosed -> curM1Bucket
                                            prevSeenM1 != null && curM1Bucket > prevSeenM1 -> prevSeenM1
                                            else -> null
                                        }
                                        if (closedM1Open != null) {
                                            scheduleProactiveClosedBarScan(symbol, closedM1Open)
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

                                    val pollNowMs = System.currentTimeMillis()
                                    signalStateManager.setFeedHealth(
                                        symbol = symbol.symbol,
                                        isConnected = true,
                                        isStale = false,
                                        reason = null,
                                        nowMs = pollNowMs
                                    )
                                    val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
                                    val updatedLocked = if (timeframe == Timeframe.M1) {
                                        signalStateManager.processExecutionCandle(
                                            symbol = symbol.symbol,
                                            candle = merged.lastOrNull(),
                                            timeframe = Timeframe.M1,
                                            nowMs = pollNowMs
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
                                            val refMs = maxOf(
                                                prevSig?.createdAtMs ?: 0L,
                                                prevSig?.entryActivatedAtMs ?: 0L
                                            )
                                            m1Snap.candles.filter { it.closeTimeMs > refMs }.forEach { m1Bar ->
                                                latest = signalStateManager.processExecutionCandle(
                                                    symbol = symbol.symbol,
                                                    candle = m1Bar,
                                                    timeframe = Timeframe.M1,
                                                    nowMs = pollNowMs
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
     * Cancels any in-flight background scan and runs an immediate full rescan.
     */
    fun analyzeAndRefresh() {
        if (_uiState.value.isAnalyzing) return
        proactiveScanJob?.cancel()
        analysisJob?.cancel()
        val sym = _uiState.value.selectedSymbol
        analysisJob = viewModelScope.launch {
            executeMultiTimeframeScan(symbol = sym, isManual = true)
        }
    }

    /**
     * Proactive closed-1M-bar scanner: runs once per newly closed 1M candle without
     * spamming heavy historical analysis on intermediate price ticks.
     */
    private fun scheduleProactiveClosedBarScan(symbol: MarketSymbol, closedBarBucketMs: Long) {
        val st = _uiState.value
        if (st.selectedSymbol.symbol != symbol.symbol) return
        if (st.isAnalyzing || proactiveScanJob?.isActive == true) return
        val lastBar = lastScanned1mBucketBySymbol[symbol.symbol] ?: -1L
        val now = System.currentTimeMillis()
        val lastWall = lastProactiveScanWallMsBySymbol[symbol.symbol] ?: 0L
        if (closedBarBucketMs <= lastBar && (now - lastWall) < 12_000L) return
        if (now - lastWall < 6_000L) return

        lastScanned1mBucketBySymbol[symbol.symbol] = maxOf(lastBar, closedBarBucketMs)
        lastProactiveScanWallMsBySymbol[symbol.symbol] = now

        proactiveScanJob = viewModelScope.launch {
            executeMultiTimeframeScan(symbol = symbol, isManual = false)
        }
    }

    private suspend fun executeMultiTimeframeScan(symbol: MarketSymbol, isManual: Boolean) {
        _uiState.update {
            if (isManual) it.copy(isAnalyzing = true, errorMessage = null)
            else it.copy(isProactiveScanning = true)
        }

        val state = _uiState.value
        if (state.selectedSymbol.symbol != symbol.symbol) {
            _uiState.update { it.copy(isAnalyzing = false, isProactiveScanning = false) }
            return
        }
        val curSettings = settings.value

        val lockToUse = if (state.feedMeta.freshness != FeedFreshness.UNAVAILABLE) activeProviderId else null
        val bundleResult = marketRepo.fetchMultiTimeframeBundle(
            symbol = symbol,
            optionalTwelveDataKey = curSettings.twelveDataApiKey,
            existingM1 = if (state.selectedTimeframe == Timeframe.M1) state.candles else emptyList(),
            lockedProviderId = lockToUse
        )

        bundleResult.onSuccess { bundle ->
            if (_uiState.value.selectedSymbol.symbol != symbol.symbol) {
                _uiState.update { it.copy(isAnalyzing = false, isProactiveScanning = false) }
                return@onSuccess
            }

            val feedIsInvalid = bundle.meta.freshness == FeedFreshness.STALE ||
                bundle.meta.freshness == FeedFreshness.DISCONNECTED ||
                bundle.meta.freshness == FeedFreshness.UNAVAILABLE ||
                !MarketDataValidator.validateInstrumentMapping(symbol, bundle.meta.instrumentCode)

            if (feedIsInvalid) {
                _uiState.update {
                    if (isManual) {
                        it.copy(
                            isAnalyzing = false,
                            isProactiveScanning = false,
                            feedMeta = bundle.meta,
                            errorMessage = "Signal generation paused: ${symbol.symbol} feed is ${bundle.meta.freshness.label}."
                        )
                    } else {
                        it.copy(isProactiveScanning = false)
                    }
                }
                return@onSuccess
            }

            activeProviderId = bundle.meta.providerId
            activeInstrumentCode = bundle.meta.instrumentCode
            if (activeTickGuard == null) {
                activeTickGuard = TickStreamGuard(symbol, state.selectedTimeframe, bundle.meta.providerId, bundle.meta.instrumentCode)
            }

            dailyCacheBySymbol[symbol.symbol] = bundle.daily

            val latestState = _uiState.value
            val fetchedTfCandles = when (latestState.selectedTimeframe) {
                Timeframe.M1 -> bundle.m1
                Timeframe.M3 -> bundle.m3
                Timeframe.M5 -> bundle.m5
                Timeframe.M15 -> bundle.m15
                Timeframe.D1 -> bundle.daily.ifEmpty { latestState.candles }
                else -> marketRepo.fetchSnapshot(
                    symbol = symbol,
                    timeframe = latestState.selectedTimeframe,
                    limit = 500,
                    optionalTwelveDataKey = curSettings.twelveDataApiKey,
                    lockedProviderId = bundle.meta.providerId
                ).getOrNull()?.candles ?: latestState.candles
            }
            val chartCandles = if (latestState.candles.isNotEmpty() && latestState.feedMeta.providerId == bundle.meta.providerId) {
                CandleUtils.mergeAndDeduplicate(latestState.candles, fetchedTfCandles, 1000)
            } else {
                fetchedTfCandles
            }

            val chartSmc = SmcStructureAnalyzer.analyzeTimeframe(
                timeframe = latestState.selectedTimeframe,
                rawCandles = chartCandles,
                dailyCandles = bundle.daily
            )

            val m30Context = if (latestState.selectedTimeframe == Timeframe.M30 && chartCandles.size >= 15) {
                chartCandles
            } else {
                CandleUtils.aggregateCandles(bundle.m1, Timeframe.M30)
            }

            val engine = MultiTimeframeSignalEngine(
                config = ScalpingEngineConfig(
                    minRiskRewardTp1 = curSettings.minRiskReward,
                    atrStopBufferMultiplier = curSettings.atrStopBufferMultiplier,
                    minSlAtrMultiple = curSettings.minSlAtrMultiple,
                    maxSlAtrMultiple = curSettings.maxSlAtrMultiple,
                    minScoreThreshold = curSettings.minScoreThreshold,
                    conditionalTriggerMethod = curSettings.conditionalTriggerMethod
                )
            )
            val execTf = if (latestState.selectedTimeframe in setOf(Timeframe.M1, Timeframe.M3, Timeframe.M5)) {
                latestState.selectedTimeframe
            } else {
                Timeframe.M1
            }
            val rawEngineResult = engine.evaluate(
                symbol = symbol.symbol,
                m15Candles = bundle.m15,
                m5Candles = bundle.m5,
                m3Candles = bundle.m3,
                m1Candles = bundle.m1,
                dailyCandles = bundle.daily,
                m30Candles = m30Context,
                bid = latestState.ticker?.bid,
                ask = latestState.ticker?.ask,
                executionTimeframe = execTf
            )
            val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
            val scanNowMs = System.currentTimeMillis()
            signalStateManager.setFeedHealth(
                symbol = symbol.symbol,
                isConnected = true,
                isStale = false,
                reason = null,
                nowMs = scanNowMs
            )
            val reconciledSigResult = signalStateManager.reconcile(
                symbol = symbol.symbol,
                engineResult = rawEngineResult,
                latestExecutionM1Candle = bundle.m1.lastOrNull(),
                nowMs = scanNowMs
            )
            val stableResult = rawEngineResult.marketForecast?.let { candidateForecast ->
                val fcRec = forecastStateManager.reconcile(
                    symbol = symbol.symbol,
                    candidate = candidateForecast,
                    latestExecCandle = bundle.m1.lastOrNull(),
                    nowMs = rawEngineResult.evaluatedAtMs
                )
                if (fcRec.changedRecords.isNotEmpty()) {
                    viewModelScope.launch {
                        runCatching { forecastRepo.saveForecasts(fcRec.changedRecords) }
                    }
                }
                reconciledSigResult.copy(
                    marketForecast = fcRec.activeForecast,
                    forecastHistory = fcRec.history
                )
            } ?: reconciledSigResult

            if (bundle.m1.isNotEmpty()) {
                cachedM1CandlesBySymbol[symbol.symbol] = bundle.m1
            }

            val activeSig = stableResult.activeSignal
            if (activeSig != null) {
                val forceCreate = activeSig.status.isActivatedTrade && activeSig.entryActivatedAtMs != null
                if (forceCreate || curSettings.autoSaveSignalsToJournal || activeSig != prevSig) {
                    syncSignalLifecycleToJournal(activeSig, prevSig)
                }
            }
            if (bundle.m1.isNotEmpty()) {
                journalRepo.reconcileMisclassifiedEntries(mapOf(symbol.symbol to bundle.m1))
            }

            val now = System.currentTimeMillis()
            bundle.m1.lastOrNull { it.isClosed }?.openTimeMs?.let { lastClosedOpen ->
                lastScanned1mBucketBySymbol[symbol.symbol] = maxOf(lastScanned1mBucketBySymbol[symbol.symbol] ?: -1L, lastClosedOpen)
            }
            lastProactiveScanWallMsBySymbol[symbol.symbol] = now

            val latestClose = chartCandles.lastOrNull()?.close
            val updatedTicker = if (latestClose != null) {
                latestState.ticker?.copy(
                    lastPrice = if (isManual) latestClose else latestState.ticker.lastPrice,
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
            } else latestState.ticker

            _uiState.update {
                if (it.selectedSymbol.symbol != symbol.symbol) {
                    it.copy(isAnalyzing = false, isProactiveScanning = false)
                } else {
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
                            timeframeCode = it.selectedTimeframe.code,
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
                        isProactiveScanning = false,
                        lastAnalysisCompletedMs = now,
                        errorMessage = if (isManual) null else it.errorMessage
                    )
                }
            }
        }.onFailure { err ->
            _uiState.update {
                if (isManual) {
                    it.copy(
                        isAnalyzing = false,
                        isProactiveScanning = false,
                        feedMeta = it.feedMeta.copy(
                            freshness = if (it.candles.isEmpty()) FeedFreshness.UNAVAILABLE else FeedFreshness.DISCONNECTED,
                            isWebSocketConnected = false,
                            statusNote = err.message
                        ),
                        errorMessage = err.message ?: "Analysis paused: unable to validate spot market data."
                    )
                } else {
                    it.copy(isProactiveScanning = false)
                }
            }
        }
    }

    /**
     * Runs empirical out-of-sample walk-forward forecast & target validation on historical 1M candles.
     */
    fun runForecastValidation() {
        if (_uiState.value.isRunningForecastValidation) return
        val st = _uiState.value
        val sym = st.selectedSymbol
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningForecastValidation = true) }
            val key = settings.value.twelveDataApiKey
            val curConfig = settings.value.let {
                ScalpingEngineConfig(
                    minRiskRewardTp1 = it.minRiskReward,
                    atrStopBufferMultiplier = it.atrStopBufferMultiplier,
                    minSlAtrMultiple = it.minSlAtrMultiple,
                    maxSlAtrMultiple = it.maxSlAtrMultiple,
                    minScoreThreshold = it.minScoreThreshold,
                    conditionalTriggerMethod = it.conditionalTriggerMethod
                )
            }
            val cached = cachedM1CandlesBySymbol[sym.symbol].orEmpty()
            val historyM1 = if (cached.size >= 360) {
                cached
            } else {
                marketRepo.fetchSnapshot(
                    symbol = sym,
                    timeframe = Timeframe.M1,
                    limit = 1000,
                    optionalTwelveDataKey = key,
                    lockedProviderId = activeProviderId
                ).getOrNull()?.candles ?: cached.ifEmpty {
                    if (st.selectedTimeframe == Timeframe.M1) st.candles else emptyList()
                }
            }
            val daily = dailyCacheBySymbol[sym.symbol].orEmpty()
            val report = withContext(Dispatchers.Default) {
                ScalpingBacktester().validateForecastsWalkForward(
                    symbol = sym.symbol,
                    allM1Candles = historyM1,
                    dailyCandles = daily,
                    config = curConfig
                )
            }
            _uiState.update {
                it.copy(
                    forecastValidationReport = report,
                    isRunningForecastValidation = false
                )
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
                    val pausedByFreshness = checked.freshness in setOf(
                        FeedFreshness.STALE,
                        FeedFreshness.DISCONNECTED,
                        FeedFreshness.UNAVAILABLE
                    )
                    val pausedSig = if (pausedByFreshness) {
                        signalStateManager.setFeedHealth(
                            symbol = st.selectedSymbol.symbol,
                            isConnected = checked.freshness != FeedFreshness.DISCONNECTED && checked.freshness != FeedFreshness.UNAVAILABLE,
                            isStale = checked.freshness == FeedFreshness.STALE,
                            reason = checked.statusNote ?: checked.freshness.label,
                            nowMs = System.currentTimeMillis()
                        )
                    } else null
                    if (checked.freshness != st.feedMeta.freshness ||
                        checked.isWebSocketConnected != st.feedMeta.isWebSocketConnected ||
                        pausedSig != null
                    ) {
                        _uiState.update {
                            val curRes = it.signalResult
                            it.copy(
                                feedMeta = checked,
                                signalResult = if (pausedSig != null && curRes != null) curRes.copy(activeSignal = pausedSig) else curRes
                            )
                        }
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

    private fun currentAllocationConfig(): PaperTradeLifecycleEngine.PaperAllocationConfig {
        val s = settings.value
        return PaperTradeLifecycleEngine.PaperAllocationConfig(
            tp1Pct = s.paperTp1AllocationPct,
            tp2Pct = s.paperTp2AllocationPct,
            tp3Pct = s.paperTp3AllocationPct,
            accountBalanceUsd = s.paperAccountBalanceUsd,
            riskPerTradePct = s.paperRiskPerTradePct
        )
    }

    private fun startOpenPaperTradesMonitor() {
        viewModelScope.launch {
            while (isActive) {
                delay(15_000L)
                val openEntries = runCatching { journalRepo.getRestorableLifecycleSignalsOnce() }.getOrElse { emptyList() }
                val activeTabSymbol = _uiState.value.selectedSymbol.symbol
                val key = settings.value.twelveDataApiKey
                for (entry in openEntries) {
                    if (entry.symbol == activeTabSymbol) continue
                    val sig = signalStateManager.getLockedSignal(entry.symbol)
                        ?: PaperTradeLifecycleEngine.toRestorableTradeSignal(entry)?.also {
                            signalStateManager.registerSignal(it)
                        }
                        ?: continue
                    val marketSym = SupportedMarkets.find(entry.symbol)
                    val snap = marketRepo.fetchSnapshot(
                        symbol = marketSym,
                        timeframe = Timeframe.M1,
                        limit = 120,
                        optionalTwelveDataKey = key,
                        forceRefresh = true
                    ).getOrNull() ?: continue
                    val bgNowMs = System.currentTimeMillis()
                    signalStateManager.setFeedHealth(
                        symbol = entry.symbol,
                        isConnected = true,
                        isStale = false,
                        reason = null,
                        nowMs = bgNowMs
                    )
                    cachedM1CandlesBySymbol[entry.symbol] = snap.candles
                    val startRef = maxOf(sig.createdAtMs, sig.entryActivatedAtMs ?: 0L)
                    val prev = sig
                    var latest = sig
                    snap.candles.filter { it.closeTimeMs > startRef }.forEach { bar ->
                        latest = signalStateManager.processExecutionCandle(
                            symbol = entry.symbol,
                            candle = bar,
                            timeframe = Timeframe.M1,
                            nowMs = bgNowMs
                        ) ?: latest
                    }
                    syncSignalLifecycleToJournal(latest, prev)
                }
            }
        }
    }

    private fun syncSignalLifecycleToJournal(updated: TradeSignal?, prev: TradeSignal?) {
        if (updated == null) return
        if (updated.id in deletedSignalIds) return
        val isActivated = updated.status.isActivatedTrade && updated.entryActivatedAtMs != null
        val notYetSaved = journalEntries.value.none { it.signalId == updated.id }
        val changed = prev == null ||
            updated.id != prev.id ||
            updated.status != prev.status ||
            updated.entryTriggeredAtMs != prev.entryTriggeredAtMs ||
            updated.entryActivatedAtMs != prev.entryActivatedAtMs ||
            updated.tp1Hit != prev.tp1Hit ||
            updated.tp2Hit != prev.tp2Hit ||
            updated.tp3Hit != prev.tp3Hit ||
            updated.isFeedStaleOrDisconnected != prev.isFeedStaleOrDisconnected
        val hasUncapturedEntry = isActivated && !capturedScreenshotKeys.contains("${updated.id}_ENTRY")
        if (!changed && !hasUncapturedEntry && !notYetSaved) return

        val shouldSync = isActivated ||
            updated.status.isAwaitingExecution ||
            settings.value.autoSaveSignalsToJournal ||
            !notYetSaved
        if (!shouldSync) return

        val chartSnapshotCandles = if (_uiState.value.selectedSymbol.symbol == updated.symbol && _uiState.value.candles.isNotEmpty()) {
            _uiState.value.candles
        } else {
            cachedM1CandlesBySymbol[updated.symbol].orEmpty()
        }
        val chartTfSnapshot = if (_uiState.value.selectedSymbol.symbol == updated.symbol) {
            _uiState.value.selectedTimeframe
        } else {
            Timeframe.M1
        }
        val m1History = cachedM1CandlesBySymbol[updated.symbol].orEmpty().ifEmpty {
            marketRepo.getCachedCandles(updated.symbol, Timeframe.M1)
        }.ifEmpty { chartSnapshotCandles }

        viewModelScope.launch {
            val syncedEntry = journalRepo.syncCanonicalSignal(
                signal = updated,
                markExecuted = false,
                allocationConfig = currentAllocationConfig(),
                candlesAfterEntry = m1History
            ) ?: return@launch

            if (!isActivated) return@launch

            val eventsToCapture = mutableListOf<Triple<PaperScreenshotEventType, Double, Long>>()
            val existingTypes = syncedEntry.screenshots.map { it.eventType }.toSet()

            if (PaperScreenshotEventType.ENTRY !in existingTypes &&
                capturedScreenshotKeys.add("${updated.id}_${PaperScreenshotEventType.ENTRY.name}")
            ) {
                eventsToCapture.add(
                    Triple(
                        PaperScreenshotEventType.ENTRY,
                        updated.actualEntryPrice ?: updated.entryPrice,
                        updated.entryActivatedAtMs ?: updated.createdAtMs
                    )
                )
            }
            if (updated.tp1Hit &&
                PaperScreenshotEventType.TP1_HIT !in existingTypes &&
                capturedScreenshotKeys.add("${updated.id}_${PaperScreenshotEventType.TP1_HIT.name}")
            ) {
                eventsToCapture.add(
                    Triple(
                        PaperScreenshotEventType.TP1_HIT,
                        updated.tp1HitPrice ?: updated.tp1,
                        updated.tp1HitAtMs ?: updated.outcomeTimestampMs ?: System.currentTimeMillis()
                    )
                )
            }
            if (updated.tp2Hit &&
                PaperScreenshotEventType.TP2_HIT !in existingTypes &&
                capturedScreenshotKeys.add("${updated.id}_${PaperScreenshotEventType.TP2_HIT.name}")
            ) {
                eventsToCapture.add(
                    Triple(
                        PaperScreenshotEventType.TP2_HIT,
                        updated.tp2HitPrice ?: updated.tp2,
                        updated.tp2HitAtMs ?: updated.outcomeTimestampMs ?: System.currentTimeMillis()
                    )
                )
            }
            if (updated.tp3Hit &&
                PaperScreenshotEventType.TP3_HIT !in existingTypes &&
                capturedScreenshotKeys.add("${updated.id}_${PaperScreenshotEventType.TP3_HIT.name}")
            ) {
                eventsToCapture.add(
                    Triple(
                        PaperScreenshotEventType.TP3_HIT,
                        updated.tp3HitPrice ?: updated.tp3,
                        updated.tp3HitAtMs ?: updated.outcomeTimestampMs ?: System.currentTimeMillis()
                    )
                )
            }
            if (updated.status == SignalStatus.STOP_LOSS_HIT &&
                PaperScreenshotEventType.SL_HIT !in existingTypes &&
                capturedScreenshotKeys.add("${updated.id}_${PaperScreenshotEventType.SL_HIT.name}")
            ) {
                eventsToCapture.add(
                    Triple(
                        PaperScreenshotEventType.SL_HIT,
                        updated.slHitPrice ?: updated.outcomePrice ?: updated.stopLoss,
                        updated.slHitAtMs ?: updated.outcomeTimestampMs ?: System.currentTimeMillis()
                    )
                )
            }

            if (eventsToCapture.isNotEmpty()) {
                val renderCandles = chartSnapshotCandles.ifEmpty { m1History }
                for ((evtType, evtPrice, evtTs) in eventsToCapture) {
                    val record = withContext(Dispatchers.IO) {
                        ChartScreenshotRenderer.captureTradeEventScreenshot(
                            context = getApplication(),
                            tradeId = syncedEntry.id,
                            signal = updated,
                            eventType = evtType,
                            eventPrice = evtPrice,
                            eventTimestampMs = evtTs,
                            candles = renderCandles,
                            timeframe = chartTfSnapshot
                        )
                    }
                    if (record != null) {
                        journalRepo.attachScreenshot(updated.id, record)
                    }
                }
            }
        }
    }

    // Journal & Performance
    fun dismissJournalStorageError() {
        _journalUiError.value = null
        journalRepo.clearStorageError()
    }

    fun retryJournalInitialization() {
        viewModelScope.launch {
            _journalUiError.value = null
            journalRepo.clearStorageError()
            journalRepo.ensureInitializedAndRecover().onFailure { err ->
                _journalUiError.value = "Retry failed: ${err.message ?: "storage error"}"
            }
            _isJournalLoaded.value = true
        }
    }

    fun logActiveSignalAsExecuted(signal: TradeSignal) {
        viewModelScope.launch {
            val latest = signalStateManager.getLockedSignal(signal.symbol) ?: signal
            deletedSignalIds.remove(signal.id)
            deletedSignalIds.remove(latest.id)
            val canMarkExecuted = latest.status.isActivatedTrade && latest.entryActivatedAtMs != null
            val saved = journalRepo.syncCanonicalSignal(
                signal = latest,
                markExecuted = canMarkExecuted,
                allocationConfig = currentAllocationConfig(),
                candlesAfterEntry = cachedM1CandlesBySymbol[latest.symbol].orEmpty()
            )
            if (saved == null && journalRepo.storageError.value == null) {
                _journalUiError.value = "Could not persist trade snapshot for ${latest.symbol}."
            } else if (saved != null) {
                _journalUiError.value = null
            }
        }
    }

    fun updateJournalEntry(entry: JournalEntry) {
        viewModelScope.launch {
            journalRepo.upsertJournalEntry(entry).fold(
                onSuccess = { _journalUiError.value = null },
                onFailure = { err ->
                    _journalUiError.value = "Failed to update ${entry.symbol}: ${err.message ?: "storage error"}"
                }
            )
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
        val cleanSymbol = symbol.trim().uppercase().ifBlank { _uiState.value.selectedSymbol.symbol }
        if (!entryPrice.isFinite() || !stopLoss.isFinite() || !tp1.isFinite() || entryPrice <= 0.0) {
            _journalUiError.value = "Invalid trade prices: entry, stop loss, and target must be positive numbers."
            return
        }
        val risk = kotlin.math.abs(entryPrice - stopLoss).coerceAtLeast(1e-8)
        val rr = kotlin.math.abs(tp1 - entryPrice) / risk
        val now = System.currentTimeMillis()
        val s = settings.value
        val accountRiskUsd = (s.paperAccountBalanceUsd * (s.paperRiskPerTradePct / 100.0)).coerceAtLeast(1.0)
        val isExecutedTrade = outcome != TradeOutcome.CONDITIONAL && outcome != TradeOutcome.ENTRY_TRIGGERED
        val isClosed = isExecutedTrade && outcome != TradeOutcome.PENDING
        val entry = JournalEntry(
            id = "MAN_${UUID.randomUUID().toString().take(12)}",
            signalId = null,
            symbol = cleanSymbol,
            direction = direction,
            wasExecuted = isExecutedTrade,
            plannedEntry = entryPrice,
            actualEntry = if (isExecutedTrade) entryPrice else null,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            actualExitPrice = exitPrice,
            outcome = outcome,
            riskRewardPlanned = rr,
            realizedRMultiple = 0.0,
            strategy = strategy.trim().ifBlank { "SMC Manual Trade" },
            score = 0,
            timeframe = _uiState.value.selectedTimeframe.code,
            analysisSnapshotSummary = "Manual trade log",
            notes = notes.trim(),
            createdAtMs = now,
            closedAtMs = if (isClosed) now else null,
            entryActivatedAtMs = if (isExecutedTrade) now else null,
            outcomeTimestampMs = if (isClosed) now else null,
            accountRiskUsd = accountRiskUsd,
            remainingQtyPct = if (outcome == TradeOutcome.PENDING) 100 else 0
        )
        viewModelScope.launch {
            journalRepo.upsertJournalEntry(entry).fold(
                onSuccess = { _journalUiError.value = null },
                onFailure = { err ->
                    _journalUiError.value = "Failed to save manual trade: ${err.message ?: "storage error"}"
                }
            )
        }
    }

    fun deleteJournalEntry(id: String) {
        val targetSignalId = journalEntries.value.firstOrNull { it.id == id }?.signalId
        if (!targetSignalId.isNullOrBlank()) {
            deletedSignalIds.add(targetSignalId)
        }
        viewModelScope.launch {
            journalRepo.deleteJournalEntry(id).fold(
                onSuccess = { _journalUiError.value = null },
                onFailure = { err ->
                    _journalUiError.value = "Failed to delete journal entry: ${err.message ?: "storage error"}"
                }
            )
        }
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

    fun saveScalpingLimits(minScore: Int, maxSlAtr: Double) {
        viewModelScope.launch { settingsRepo.updateScalpingLimits(minScore, maxSlAtr) }
    }

    fun saveConditionalTriggerMethod(method: EntryTriggerMethod) {
        viewModelScope.launch {
            settingsRepo.updateConditionalTriggerMethod(method)
            val activeSym = _uiState.value.selectedSymbol.symbol
            val prev = signalStateManager.getLockedSignal(activeSym)
            val updated = signalStateManager.updateConditionalTriggerMethod(activeSym, method)
            if (updated != null && updated != prev) {
                syncSignalLifecycleToJournal(updated, prev)
                _uiState.update { st ->
                    val cur = st.signalResult
                    st.copy(signalResult = cur?.copy(activeSignal = updated))
                }
            }
        }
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

    fun savePaperTradingSettings(
        tp1Pct: Int,
        tp2Pct: Int,
        tp3Pct: Int,
        balanceUsd: Double,
        riskPct: Double,
        moveSlToBeAfterTp1: Boolean
    ) {
        viewModelScope.launch {
            settingsRepo.updatePaperTradingSettings(
                tp1Pct = tp1Pct,
                tp2Pct = tp2Pct,
                tp3Pct = tp3Pct,
                balanceUsd = balanceUsd,
                riskPct = riskPct,
                moveSlToBeAfterTp1 = moveSlToBeAfterTp1
            )
            signalStateManager.moveSlToBreakevenAfterTp1 = moveSlToBeAfterTp1
        }
    }

    override fun onCleared() {
        super.onCleared()
        streamJob?.cancel()
        executionM1Job?.cancel()
        pollJob?.cancel()
        analysisJob?.cancel()
        proactiveScanJob?.cancel()
        marketRepo.shutdown()
    }
}
