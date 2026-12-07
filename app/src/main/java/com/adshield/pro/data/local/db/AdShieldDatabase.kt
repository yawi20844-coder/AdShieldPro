package com.adshield.pro.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        DnsLogEntity::class,
        CustomRuleEntity::class,
        FilterSourceEntity::class,
        DailyStatEntity::class,
        AppDailyStatEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class AdShieldDatabase : RoomDatabase() {
    abstract fun adShieldDao(): AdShieldDao

    companion object {
        const val DATABASE_NAME = "adshield_pro_v2.db"

        /**
         * Explicit Room schema migration from v1 to v2 adding `etag_or_hash` to `filter_sources`
         * and creating indices on `dns_logs` for fast query filtering.
         */
        /**
         * v2 -> v3: adds the per-app daily tally table.
         *
         * A real migration, not a destructive fallback: the DNS logs and statistics a user has
         * already accumulated are the evidence the app shows them, and wiping them to add a table
         * would be the kind of silent data loss this codebase keeps having to fix.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS app_daily_stats (" +
                        "date_epoch_day INTEGER NOT NULL, " +
                        "package_name TEXT NOT NULL, " +
                        "app_name TEXT NOT NULL, " +
                        "total_queries INTEGER NOT NULL, " +
                        "blocked_queries INTEGER NOT NULL, " +
                        "PRIMARY KEY(date_epoch_day, package_name))"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_app_daily_stats_date_epoch_day " +
                        "ON app_daily_stats(date_epoch_day)"
                )
            }
        }

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE filter_sources ADD COLUMN etag_or_hash TEXT NOT NULL DEFAULT ''"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_dns_logs_is_blocked ON dns_logs(is_blocked)"
                )
            }
        }
    }
}
