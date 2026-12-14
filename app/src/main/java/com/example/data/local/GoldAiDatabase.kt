package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [JournalEntryEntity::class, ChartDrawingEntity::class],
    version = 2,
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

        fun getInstance(context: Context): GoldAiDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GoldAiDatabase::class.java,
                    "gold_ai_pro_local.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
