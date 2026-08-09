package com.ivy.data.db.migration.sms

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Migration 131 → 132: adds the `balance_observations` table used to store
 * authoritative balance readings extracted from financial SMS
 * ("Your current balance is ETB X").
 *
 * Additive only (CREATE TABLE) — no existing table or column is modified, so
 * all existing Ivy data and the SMS tables added in 130→131 remain valid.
 */
class Migration131to132_BalanceObservations : Migration(131, 132) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS balance_observations (
                id TEXT NOT NULL,
                provider TEXT NOT NULL,
                accountSuffix TEXT NOT NULL,
                balance REAL NOT NULL,
                currency TEXT NOT NULL,
                observedAt INTEGER NOT NULL,
                sourceImportRecordId TEXT,
                confidence TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_balance_observations_provider_accountSuffix_observedAt
                ON balance_observations(provider, accountSuffix, observedAt)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_balance_observations_sourceImportRecordId
                ON balance_observations(sourceImportRecordId)
            """.trimIndent()
        )
    }
}
