package com.ivy.data.db.migration.sms

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Migration 130 → 131: adds the Ethiopian SMS integration tables.
 *
 * All changes are **additive** (CREATE TABLE only) — no existing table or
 * column is modified, so all existing Ivy data remains valid.
 */
class Migration130to131_SmsIntegration : Migration(130, 131) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS account_external_identifiers (
                id TEXT NOT NULL,
                provider TEXT NOT NULL,
                identifierType TEXT NOT NULL,
                normalizedSuffix TEXT NOT NULL,
                ivyAccountId TEXT NOT NULL,
                label TEXT,
                PRIMARY KEY(id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS
                index_account_external_identifiers_provider_normalizedSuffix
                ON account_external_identifiers(provider, normalizedSuffix)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_account_external_identifiers_ivyAccountId
                ON account_external_identifiers(ivyAccountId)
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sms_import_records (
                id TEXT NOT NULL,
                provider TEXT NOT NULL,
                transactionReference TEXT,
                rawMessageHash TEXT NOT NULL,
                smsReceivedAt INTEGER NOT NULL,
                dedupKey TEXT NOT NULL,
                importedTransactionId TEXT,
                status TEXT NOT NULL,
                amount REAL NOT NULL,
                currency TEXT NOT NULL,
                fee REAL,
                vat REAL,
                drrf REAL,
                totalAmount REAL,
                sourceAccountSuffix TEXT,
                destinationAccountSuffix TEXT,
                counterpartyName TEXT,
                merchantName TEXT,
                merchantId TEXT,
                description TEXT,
                parseConfidence TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS
                index_sms_import_records_dedupKey
                ON sms_import_records(dedupKey)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_sms_import_records_importedTransactionId
                ON sms_import_records(importedTransactionId)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_sms_import_records_status
                ON sms_import_records(status)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_sms_import_records_provider_transactionReference
                ON sms_import_records(provider, transactionReference)
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS merchant_category_rules (
                id TEXT NOT NULL,
                merchantPattern TEXT NOT NULL,
                categoryId TEXT NOT NULL,
                provider TEXT,
                userOverride INTEGER NOT NULL,
                learned INTEGER NOT NULL,
                learnedFromTransactionId TEXT,
                PRIMARY KEY(id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_merchant_category_rules_merchantPattern
                ON merchant_category_rules(merchantPattern)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_merchant_category_rules_categoryId
                ON merchant_category_rules(categoryId)
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS transaction_matches (
                id TEXT NOT NULL,
                importRecordAId TEXT NOT NULL,
                importRecordBId TEXT NOT NULL,
                transferTransactionId TEXT NOT NULL,
                confidence TEXT NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_transaction_matches_importRecordAId
                ON transaction_matches(importRecordAId)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_transaction_matches_importRecordBId
                ON transaction_matches(importRecordBId)
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE INDEX IF NOT EXISTS
                index_transaction_matches_transferTransactionId
                ON transaction_matches(transferTransactionId)
            """.trimIndent()
        )
    }
}
