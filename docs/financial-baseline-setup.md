# Initial Financial Setup & Historical SMS Import — Implementation Plan

This document covers two capabilities added to the Ivy Wallet fork:

1. **Initial financial setup** — establishing the user's real current financial
   position on first run by scanning the existing SMS inbox.
2. **Historical SMS import** — reprocessing existing financial SMS through the
   *same* ingestion pipeline used for live `SMS_RECEIVED` broadcasts, so the
   transaction date is preserved and import remains idempotent.

It also records the design decisions behind the balance-observation model and
how the setup integrates with Ivy's existing account/balance architecture
without introducing a parallel accounting engine.

---

## 1. Existing architecture discovered

### SMS ingestion pipeline (already implemented at c31111c)

```
SMS_RECEIVED
  → SmsReceiver (BroadcastReceiver, guarded by android:permission="BROADCAST_SMS")
  → SmsWorker (HiltWorker, CoroutineWorker, offline)
  → SmsIngestionCoordinator.process(SmsMessage)
      1. ProviderParserRegistry.parse()  — selects the matching FinancialSmsParser
      2. DeduplicationService.check()     — idempotency key (provider:ref | provider:hash)
      3. IvyTransactionWriter.write()     — AccountMatcher → TransactionClassifier → TransactionRepository.save()
      4. DeduplicationService.persistRecord() — stores SmsImportRecordEntity
      5. TransferReconciler.findCounterpart() — confidence-based leg matching
```

Key classes (do **not** redesign these):

| Layer | File | Role |
|-------|------|------|
| Model | `com.ivy.sms.model.SmsMessage` | sender, body, receivedAt, id |
| Model | `com.ivy.sms.model.ParsedFinancialTransaction` | normalized transaction, **already has `balanceAfter: BigDecimal?`** |
| Parser | `com.ivy.sms.parser.FinancialSmsParser` | `canParse` + `parse` per provider |
| Parser | `com.ivy.sms.parser.ProviderParserRegistry` | selects parser; returns null for unsupported |
| Ingest | `com.ivy.sms.ingest.DeduplicationService` | dedup key + `sms_import_records` persistence |
| Ingest | `com.ivy.sms.ingest.IvyTransactionWriter` | builds Ivy `Transaction` + posts `DataWriteEvent` |
| Ingest | `com.ivy.sms.ingest.AccountMatcher` | masked-suffix → Ivy `AccountId` |
| Ingest | `com.ivy.sms.ingest.TransferReconciler` | confidence-based transfer-leg pairing |
| Classify | `com.ivy.sms.classify.TransactionClassifier` | offline deterministic categorization |
| Receive | `com.ivy.sms.receive.SmsReceiver` / `SmsWorker` | broadcast → WorkManager handoff |

### Room schema

`IvyRoomDatabase` is at **version 131**. Migration `130→131_SmsIntegration`
added four tables additively: `account_external_identifiers`,
`sms_import_records`, `merchant_category_rules`, `transaction_matches`. No
existing Ivy table was modified.

### Existing transaction/account data model

- `Transaction` is a sealed interface (`Income | Expense | Transfer`). Fees are
  **not** on this model — they live on `SmsImportRecordEntity` so spending
  statistics are not inflated.
- `Account` has no "opening balance" field. Ivy computes balance by summing
  transactions (`AccountBalanceUseCase` → `BalanceBuilder`). An opening
  balance is established during onboarding by `AccountCreator.createAccount`
  → `WalletAccountLogic.adjustBalance`, which writes a balancing
  income/expense transaction. **The setup flow reuses this exact mechanism.**

### Gap identified

The parsers **already extract** `balanceAfter` from "Your current balance is
ETB X" lines, but `SmsImportRecordEntity` does **not persist** it. Balance
observations are discarded today. This is the one schema addition required to
satisfy Parts 5–7 (authoritative balance observations).

---

## 2. Balance observation model (Parts 5–7)

### New entity: `BalanceObservationEntity`

```
balance_observations
  id              TEXT PRIMARY KEY
  provider        TEXT NOT NULL
  accountSuffix   TEXT NOT NULL          (normalized 4-digit, never full number)
  balance         REAL NOT NULL
  currency        TEXT NOT NULL
  observedAt      INTEGER NOT NULL       (Instant — the SMS transaction/delivery time)
  sourceImportRecordId TEXT              (FK → sms_import_records.id, nullable)
  confidence      TEXT NOT NULL          (HIGH/MEDIUM/LOW)
```

Indexes: `(provider, accountSuffix, observedAt)` for "latest observation per
account" queries.

### Why a separate table, not a column

A single account can have many balance observations over time
(`15 Jul → X`, `28 Jul → Y`, `09 Aug → Z`). Storing only the latest would lose
the audit trail and make it impossible to explain a balance from history.
A side table (like `sms_import_records` for fees) keeps the change minimal and
non-destructive.

### Selection rule

`BalanceObservationDao.findLatestForAccount(provider, suffix)` returns the
most recent observation by `observedAt`. This authoritative value is presented
to the user during setup as the *detected* balance. The user may confirm or
override it; the override goes through `AccountCreator.createAccount` /
`editAccount` → `adjustBalance`, so Ivy's own balance stays the source of
truth going forward.

### Authoritative vs reconstructed

Per Part 7, the SMS-observed balance is treated as **stronger evidence** than
reconstructing from an incomplete SMS history (older SMS may be missing, some
transactions generate no SMS, fees vary). The setup screen shows the observed
balance and lets the user correct it — it never silently reconstructs.

---

## 3. Historical SMS import (Parts 1–4)

### Reuse, do not duplicate

There is **no second historical parser**. Historical import reuses
`SmsIngestionCoordinator.process()` — the same path as live SMS. The only new
component is the *reader* that pulls existing messages from the Android SMS
inbox (`Telephony.Sms.CONTENT_URI`) via `ContentResolver`.

```
HistoricalSmsScanner.scanInbox(context)
  → query Telephony.Sms (date, address, body)
  → build SmsMessage(sender, body, receivedAt = Instant.ofEpochMilli(date))
  → for each: coordinator.process(message)
        (parse → dedup → resolve → classify → persist → reconcile)
```

### Original date preservation (Part 4)

`SmsMessage.receivedAt` is set from the SMS `date` column (the original
delivery time), **not** `now`. `IvyTransactionWriter` already prefers
`parsed.timestamp` (from the SMS body) and falls back to
`message.receivedAt`. So a 15-July CBE transfer imported on 09-August appears
at 15-July in Ivy's history — never "today".

### Idempotency (Part 3)

Because historical import flows through `coordinator.process()`, the existing
`DeduplicationService` applies unchanged:

- `dedupKey = provider:transactionReference` (or `provider:rawMessageHash`)
- `sms_import_records` unique index on `dedupKey` prevents duplicates.

A historical SMS later redelivered as a live `SMS_RECEIVED` hits the same
dedup key → `IngestionResult.Duplicate` → no second transaction. Safe across
restart, rescan, and WorkManager retry.

### Bounded scan

The inbox query is bounded (`LIMIT`, ascending by date) and processed in
batches on IO. Unsupported messages return `null` from
`ProviderParserRegistry.parse()` and are skipped — no false positives.

### Resumability (Part 12)

Setup progress is persisted in the `sms_settings` DataStore
(`setup_stage` enum). If the app is closed mid-scan, reopening resumes from
the correct stage rather than restarting or duplicating.

---

## 4. Initial setup flow (Parts 8–13)

```
Install
 → Welcome / financial setup screen
 → Request SMS permission (runtime)
 → Scan existing financial SMS (HistoricalSmsScanner)
 → Detect accounts + balances (BalanceObservationDao.findLatestForAccount)
 → Show detected accounts (confirm / edit / exclude / link)
 → Ask cash on hand (ETB 0 allowed)
 → Allow manual additional accounts (+ Add account)
 → Show starting financial position (Total available)
 → Confirm
 → Enable ingestion + normal SMS tracking
```

### Cash on hand (Part 9)

Creates/uses an Ivy `Account` with currency ETB named "Cash" via
`AccountCreator.createAccount(balance = entered)`. No separate cash system.

### Manual accounts (Part 10)

Same `AccountCreator.createAccount` path with a type picker
(Savings / Other bank / Cash / Mobile wallet / Foreign currency / Other).

### Net position (Part 11)

Computed with the existing `AccountBalanceUseCase` per account, summed across
accounts where `includeInBalance = true`. Labeled **"Total available"** (not
"net worth") since it represents liquid balances, not assets/liabilities.

### Normal operation after setup (Part 13)

Historical import runs once during setup. After confirmation, ingestion is
enabled (`SmsIngestionEnabledProvider.setEnabled(true)`) and live
`SmsReceiver` handles new SMS. A "Rescan financial SMS" action is available
in SMS Finance settings for manual re-runs (idempotent).

---

## 5. Database changes

One additive migration: **131 → 132** (`Migration131to132_BalanceObservations`).

- `CREATE TABLE balance_observations` (+ 2 indexes)
- No existing table or column modified.
- `BalanceObservationEntity` + `BalanceObservationDao` +
  `WriteBalanceObservationDao` registered in `IvyRoomDatabase`.
- `DeduplicationService.persistRecord` extended to also write a
  `BalanceObservationEntity` when `parsed.balanceAfter != null` (only 4-digit
  suffix stored).

Schema exported to
`shared/data/core/schemas/com.ivy.data.db.IvyRoomDatabase/132.json`.

---

## 6. Android permissions

No new permissions. `RECEIVE_SMS` / `READ_SMS` already declared in
`shared/data/sms/src/main/AndroidManifest.xml`. Historical import uses
`READ_SMS` (reading the inbox), which is requested at runtime during setup.

`allowBackup="false"` is already set in the app manifest (see security audit).

---

## 7. Testing strategy

- **Historical import**: scanner builds correct `SmsMessage` with original
  date; idempotency across scan + live delivery; unsupported SMS skipped.
- **Balance observations**: persisted from `balanceAfter`; latest-per-account
  selection; multiple observations over time; missing balance handled.
- **Security regression**: malformed/oversized/Unicode SMS, invalid/negative/
  huge amounts, duplicate refs, spoofed sender, worker never crashes.
- All existing parser tests (32) re-run after changes to confirm no
  financial-correctness regression (Part 31).
