package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [JournalEntryEntity::class, ChartDrawingEntity::class],
    version = 3,
    exportSchema = false
)
abstract class GoldAiDatabase : RoomDatabase() {
    abstract fun journalDao(): JournalDao
    abstract fun chartDrawingDao(): ChartDrawingDao

    companion object {
        @Volatile
        private var INSTANCE: GoldAiDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN entryActivatedAtMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN outcomeTimestampMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN outcomeVerificationNote TEXT")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp1Hit INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp1HitPrice REAL")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp1HitAtMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp2Hit INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp2HitPrice REAL")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp2HitAtMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp3Hit INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp3HitPrice REAL")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tp3HitAtMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN slHit INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN slHitPrice REAL")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN slHitAtMs INTEGER")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN allocationTp1Pct INTEGER NOT NULL DEFAULT 50")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN allocationTp2Pct INTEGER NOT NULL DEFAULT 30")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN allocationTp3Pct INTEGER NOT NULL DEFAULT 20")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN remainingQtyPct INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN grossRMultiple REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tradingCostR REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tradingCostUsd REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN accountRiskUsd REAL NOT NULL DEFAULT 100.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN realizedPnlUsd REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN finalResult TEXT NOT NULL DEFAULT 'OPEN'")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN executionSpread REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN executionSlippage REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN atrAtEntry REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN htfBiasSnapshot TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN entryReasoning TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN tpSuccessAnalysis TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN slFailureAnalysis TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN screenshotsJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN partialClosesJson TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE journal_entries ADD COLUMN progressEventsJson TEXT NOT NULL DEFAULT '[]'")
            }
        }

        fun getInstance(context: Context): GoldAiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GoldAiDatabase::class.java,
                    "gold_ai_pro_local.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
