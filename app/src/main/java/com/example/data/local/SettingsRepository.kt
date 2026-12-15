package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.PositionBoxPresentation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "gold_ai_settings")

data class TerminalSettings(
    val selectedSymbol: String = "BTCUSDT",
    val selectedTimeframe: String = "1m",
    val twelveDataApiKey: String = "",
    val minRiskReward: Double = 3.0,
    val atrStopBufferMultiplier: Double = 0.12,
    val minScoreThreshold: Int = 70,
    val minSlAtrMultiple: Double = 0.35,
    val maxSlAtrMultiple: Double = 1.65,
    val showVolumeBars: Boolean = false,
    val showSignalPositionBox: Boolean = true,
    val autoSaveSignalsToJournal: Boolean = true,
    val defaultRightOffsetBars: Float = 24f,
    val paperTp1AllocationPct: Int = 50,
    val paperTp2AllocationPct: Int = 30,
    val paperTp3AllocationPct: Int = 20,
    val paperAccountBalanceUsd: Double = 10_000.0,
    val paperRiskPerTradePct: Double = 1.0,
    val moveSlToBeAfterTp1: Boolean = false,
    val conditionalTriggerMethod: EntryTriggerMethod = EntryTriggerMethod.ZONE_REJECTION_CLOSE
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SELECTED_SYMBOL = stringPreferencesKey("selected_symbol")
        val SELECTED_TIMEFRAME = stringPreferencesKey("selected_timeframe")
        val TWELVE_DATA_KEY = stringPreferencesKey("twelve_data_api_key")
        val MIN_RR = doublePreferencesKey("min_risk_reward")
        val ATR_BUFFER = doublePreferencesKey("atr_stop_buffer")
        val MIN_SCORE_THRESHOLD = intPreferencesKey("min_score_threshold")
        val MIN_SL_ATR = doublePreferencesKey("min_sl_atr_multiple")
        val MAX_SL_ATR = doublePreferencesKey("max_sl_atr_multiple")
        val SHOW_VOLUME_BARS = booleanPreferencesKey("show_volume_bars")
        val SHOW_SIGNAL_BOX = booleanPreferencesKey("show_signal_box")
        val AUTO_SAVE_SIGNALS = booleanPreferencesKey("auto_save_signals")
        val DEFAULT_RIGHT_OFFSET_BARS = floatPreferencesKey("default_right_offset_bars")
        val POSITION_BOX_OVERRIDES = stringPreferencesKey("position_box_overrides")
        val PAPER_TP1_PCT = intPreferencesKey("paper_tp1_pct")
        val PAPER_TP2_PCT = intPreferencesKey("paper_tp2_pct")
        val PAPER_TP3_PCT = intPreferencesKey("paper_tp3_pct")
        val PAPER_BALANCE_USD = doublePreferencesKey("paper_balance_usd")
        val PAPER_RISK_PCT = doublePreferencesKey("paper_risk_pct")
        val MOVE_SL_TO_BE_AFTER_TP1 = booleanPreferencesKey("move_sl_to_be_after_tp1")
        val CONDITIONAL_TRIGGER_METHOD = stringPreferencesKey("conditional_trigger_method")
    }

    val settingsFlow: Flow<TerminalSettings> = context.settingsDataStore.data.map { prefs ->
        val rawTp1 = (prefs[Keys.PAPER_TP1_PCT] ?: 50).coerceIn(0, 100)
        val rawTp2 = (prefs[Keys.PAPER_TP2_PCT] ?: 30).coerceIn(0, 100 - rawTp1)
        val rawTp3 = (100 - rawTp1 - rawTp2).coerceIn(0, 100)
        TerminalSettings(
            selectedSymbol = prefs[Keys.SELECTED_SYMBOL] ?: "BTCUSDT",
            selectedTimeframe = prefs[Keys.SELECTED_TIMEFRAME] ?: "1m",
            twelveDataApiKey = prefs[Keys.TWELVE_DATA_KEY] ?: "",
            minRiskReward = (prefs[Keys.MIN_RR] ?: 3.0).coerceIn(1.0, 4.0),
            atrStopBufferMultiplier = (prefs[Keys.ATR_BUFFER] ?: 0.12).coerceIn(0.05, 0.50),
            minScoreThreshold = (prefs[Keys.MIN_SCORE_THRESHOLD] ?: 70).coerceIn(60, 90),
            minSlAtrMultiple = (prefs[Keys.MIN_SL_ATR] ?: 0.35).coerceIn(0.25, 0.8),
            maxSlAtrMultiple = (prefs[Keys.MAX_SL_ATR] ?: 1.65).coerceIn(1.0, 2.5),
            showVolumeBars = prefs[Keys.SHOW_VOLUME_BARS] ?: false,
            showSignalPositionBox = prefs[Keys.SHOW_SIGNAL_BOX] ?: true,
            autoSaveSignalsToJournal = prefs[Keys.AUTO_SAVE_SIGNALS] ?: true,
            defaultRightOffsetBars = (prefs[Keys.DEFAULT_RIGHT_OFFSET_BARS] ?: 24f).coerceIn(10f, 40f),
            paperTp1AllocationPct = rawTp1,
            paperTp2AllocationPct = rawTp2,
            paperTp3AllocationPct = rawTp3,
            paperAccountBalanceUsd = (prefs[Keys.PAPER_BALANCE_USD] ?: 10_000.0).coerceIn(100.0, 10_000_000.0),
            paperRiskPerTradePct = (prefs[Keys.PAPER_RISK_PCT] ?: 1.0).coerceIn(0.1, 10.0),
            moveSlToBeAfterTp1 = prefs[Keys.MOVE_SL_TO_BE_AFTER_TP1] ?: false,
            conditionalTriggerMethod = prefs[Keys.CONDITIONAL_TRIGGER_METHOD]?.let { raw ->
                EntryTriggerMethod.entries.firstOrNull { it.name == raw }
            } ?: EntryTriggerMethod.ZONE_REJECTION_CLOSE
        )
    }

    val positionBoxOverridesFlow: Flow<Map<String, PositionBoxPresentation>> =
        context.settingsDataStore.data.map { prefs ->
            parsePositionBoxOverrides(prefs[Keys.POSITION_BOX_OVERRIDES])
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
            it[Keys.ATR_BUFFER] = atrBuffer.coerceIn(0.05, 0.50)
        }
    }

    suspend fun updateScalpingLimits(minScore: Int, maxSlAtr: Double) {
        context.settingsDataStore.edit {
            it[Keys.MIN_SCORE_THRESHOLD] = minScore.coerceIn(60, 90)
            it[Keys.MAX_SL_ATR] = maxSlAtr.coerceIn(1.0, 2.5)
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

    suspend fun updatePaperTradingSettings(
        tp1Pct: Int,
        tp2Pct: Int,
        tp3Pct: Int,
        balanceUsd: Double,
        riskPct: Double,
        moveSlToBeAfterTp1: Boolean
    ) {
        val safeTp1 = tp1Pct.coerceIn(0, 100)
        val safeTp2 = tp2Pct.coerceIn(0, 100 - safeTp1)
        val safeTp3 = (100 - safeTp1 - safeTp2).coerceIn(0, 100)
        context.settingsDataStore.edit {
            it[Keys.PAPER_TP1_PCT] = safeTp1
            it[Keys.PAPER_TP2_PCT] = safeTp2
            it[Keys.PAPER_TP3_PCT] = safeTp3
            it[Keys.PAPER_BALANCE_USD] = balanceUsd.coerceIn(100.0, 10_000_000.0)
            it[Keys.PAPER_RISK_PCT] = riskPct.coerceIn(0.1, 10.0)
            it[Keys.MOVE_SL_TO_BE_AFTER_TP1] = moveSlToBeAfterTp1
        }
    }

    suspend fun updateConditionalTriggerMethod(method: EntryTriggerMethod) {
        context.settingsDataStore.edit {
            it[Keys.CONDITIONAL_TRIGGER_METHOD] = method.name
        }
    }

    suspend fun savePositionBoxPresentation(presentation: PositionBoxPresentation) {
        context.settingsDataStore.edit { prefs ->
            val current = parsePositionBoxOverrides(prefs[Keys.POSITION_BOX_OVERRIDES]).toMutableMap()
            current[presentation.signalId] = presentation.copy(isSelected = false)
            val trimmed = current.values.toList().takeLast(40)
            val arr = JSONArray()
            for (item in trimmed) {
                arr.put(
                    JSONObject().apply {
                        put("signalId", item.signalId)
                        put("startTimeMs", item.startTimeMs)
                        put("endTimeMs", item.endTimeMs)
                    }
                )
            }
            prefs[Keys.POSITION_BOX_OVERRIDES] = arr.toString()
        }
    }

    private fun parsePositionBoxOverrides(raw: String?): Map<String, PositionBoxPresentation> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val arr = JSONArray(raw)
            val result = LinkedHashMap<String, PositionBoxPresentation>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val id = obj.optString("signalId")
                if (id.isNotBlank()) {
                    val startMs = obj.getLong("startTimeMs")
                    val endMs = obj.getLong("endTimeMs")
                    result[id] = PositionBoxPresentation(
                        signalId = id,
                        startTimeMs = startMs,
                        endTimeMs = endMs,
                        isSelected = false
                    )
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
