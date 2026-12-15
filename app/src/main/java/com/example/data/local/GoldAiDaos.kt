package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface JournalDao {
    @Query("SELECT * FROM journal_entries ORDER BY createdAtMs DESC")
    fun observeAllEntries(): Flow<List<JournalEntryEntity>>

    @Query("SELECT * FROM journal_entries ORDER BY createdAtMs DESC")
    suspend fun getAllEntriesOnce(): List<JournalEntryEntity>

    @Query("SELECT * FROM journal_entries WHERE id = :id LIMIT 1")
    suspend fun findById(id: String): JournalEntryEntity?

    @Query("SELECT * FROM journal_entries WHERE signalId = :signalId LIMIT 1")
    suspend fun findBySignalId(signalId: String): JournalEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEntry(entry: JournalEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<JournalEntryEntity>)

    @Query("DELETE FROM journal_entries WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM journal_entries")
    suspend fun clearAll()
}

@Dao
interface ChartDrawingDao {
    @Query("SELECT * FROM chart_drawings WHERE symbol = :symbol AND timeframe = :timeframe ORDER BY createdAtMs ASC")
    fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawingEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDrawing(drawing: ChartDrawingEntity)

    @Query("DELETE FROM chart_drawings WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM chart_drawings WHERE symbol = :symbol AND timeframe = :timeframe")
    suspend fun clearForSymbolTimeframe(symbol: String, timeframe: String)
}

@Dao
interface ForecastDao {
    @Query("SELECT * FROM market_forecasts WHERE symbol = :symbol ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentForSymbol(symbol: String, limit: Int = 30): Flow<List<ForecastEntity>>

    @Query("SELECT * FROM market_forecasts WHERE symbol = :symbol ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getRecentForSymbolOnce(symbol: String, limit: Int = 30): List<ForecastEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertForecast(entity: ForecastEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ForecastEntity>)
}
