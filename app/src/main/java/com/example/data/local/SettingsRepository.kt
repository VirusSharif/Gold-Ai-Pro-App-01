package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "gold_ai_settings")

data class TerminalSettings(
    val selectedSymbol: String = "BTCUSDT",
    val selectedTimeframe: String = "1m",
    val twelveDataApiKey: String = "",
    val minRiskReward: Double = 1.25,
    val atrStopBufferMultiplier: Double = 0.25,
    val showVolumeBars: Boolean = false,
    val showSignalPositionBox: Boolean = true,
    val autoSaveSignalsToJournal: Boolean = true,
    val defaultRightOffsetBars: Float = 24f
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SELECTED_SYMBOL = stringPreferencesKey("selected_symbol")
        val SELECTED_TIMEFRAME = stringPreferencesKey("selected_timeframe")
        val TWELVE_DATA_KEY = stringPreferencesKey("twelve_data_api_key")
        val MIN_RR = doublePreferencesKey("min_risk_reward")
        val ATR_BUFFER = doublePreferencesKey("atr_stop_buffer")
        val SHOW_VOLUME_BARS = booleanPreferencesKey("show_volume_bars")
        val SHOW_SIGNAL_BOX = booleanPreferencesKey("show_signal_box")
        val AUTO_SAVE_SIGNALS = booleanPreferencesKey("auto_save_signals")
        val DEFAULT_RIGHT_OFFSET_BARS = floatPreferencesKey("default_right_offset_bars")
    }

    val settingsFlow: Flow<TerminalSettings> = context.settingsDataStore.data.map { prefs ->
        TerminalSettings(
            selectedSymbol = prefs[Keys.SELECTED_SYMBOL] ?: "BTCUSDT",
            selectedTimeframe = prefs[Keys.SELECTED_TIMEFRAME] ?: "1m",
            twelveDataApiKey = prefs[Keys.TWELVE_DATA_KEY] ?: "",
            minRiskReward = prefs[Keys.MIN_RR] ?: 1.25,
            atrStopBufferMultiplier = prefs[Keys.ATR_BUFFER] ?: 0.25,
            showVolumeBars = prefs[Keys.SHOW_VOLUME_BARS] ?: false,
            showSignalPositionBox = prefs[Keys.SHOW_SIGNAL_BOX] ?: true,
            autoSaveSignalsToJournal = prefs[Keys.AUTO_SAVE_SIGNALS] ?: true,
            defaultRightOffsetBars = (prefs[Keys.DEFAULT_RIGHT_OFFSET_BARS] ?: 24f).coerceIn(10f, 40f)
        )
    }

    suspend fun updateSelectedSymbol(symbol: String) {
        context.settingsDataStore.edit { it[Keys.SELECTED_SYMBOL] = symbol }
    }

    suspend fun updateSelectedTimeframe(timeframeCode: String) {
        context.settingsDataStore.edit { it[Keys.SELECTED_TIMEFRAME] = timeframeCode }
    }

    suspend fun updateTwelveDataKey(key: String) {
        context.settingsDataStore.edit { it[Keys.TWELVE_DATA_KEY] = key.trim() }
    }

    suspend fun updateStrategyParams(minRr: Double, atrBuffer: Double) {
        context.settingsDataStore.edit {
            it[Keys.MIN_RR] = minRr.coerceIn(1.0, 4.0)
            it[Keys.ATR_BUFFER] = atrBuffer.coerceIn(0.05, 1.0)
        }
    }

    suspend fun updateOverlayToggles(
        showVolumeBars: Boolean,
        showSignalBox: Boolean,
        autoSaveSignals: Boolean
    ) {
        context.settingsDataStore.edit {
            it[Keys.SHOW_VOLUME_BARS] = showVolumeBars
            it[Keys.SHOW_SIGNAL_BOX] = showSignalBox
            it[Keys.AUTO_SAVE_SIGNALS] = autoSaveSignals
        }
    }
}
