# Ethiopian Financial SMS Integration — Implementation Plan

This document records the repository audit performed before implementation and
the architecture chosen for automatic ingestion of Ethiopian financial SMS
notifications (CBE, Dashen, Telebirr, M-PESA) into Ivy Wallet.

The guiding principle is to **extend** Ivy Wallet's existing architecture, not
replace it. All new code lives in a dedicated, self-contained module that
depends on Ivy's existing domain/data layer. No Ivy UX, data model, or feature
is removed or rewritten.

---

## 1. Existing architecture discovered

### Module layout

Ivy Wallet is a multi-module Gradle project (Kotlin + Jetpack Compose +
Hilt + Room). Convention plugins live in `buildSrc/`.

- `app` — application entry point (`IvyAndroidApp`, `RootActivity`, `IvyNavGraph`).
- `shared/base` — `TransactionType`, `SharedPrefs`, `TimeProvider`, Toaster, etc.
- `shared/data/model` — pure domain models (`Transaction`, `Account`, `Category`, `Value`).
- `shared/data/core` — Room database (`IvyRoomDatabase`), entities, DAOs,
  repositories, mappers, backup/restore, DI modules.
- `shared/domain` — use cases, features (feature-flag system), `AppStarter`.
- `shared/ui/core`, `shared/ui/navigation` — Compose UI base, `Screen`/`Navigation`.
- `temp/legacy-code` — legacy domain logic (account/transaction creators,
  notification reminder worker, CSV import). Deprecated but actively used.
- `feature/*` — Compose feature screens (settings, edit-transaction, accounts, etc.).
- `widget/*` — home-screen widgets.

### Transaction domain model (`shared/data/model`)

`Transaction` is a **sealed interface** with three variants:

- `Income(account, value)`
- `Expense(account, value)`
- `Transfer(fromAccount, fromValue, toAccount, toValue)`

Common fields: `id: TransactionId (UUID)`, `title`, `description`,
`category: CategoryId?`, `time: Instant`, `settled: Boolean`,
`metadata: TransactionMetadata`, `tags: List<TagId>`.

`TransactionMetadata` already holds `recurringRuleId`, `paidForDateTime`,
`loanId`, `loanRecordId`. **There is no fee/VAT field today.**

`Value`/`PositiveValue` wrap `amount + asset (AssetCode)`. `AssetCode` is a
3-letter currency code (e.g. `ETB`).

### Account / Category models

- `Account(id, name, asset, color, icon, includeInBalance, orderNum)`.
- `Category(id, name, color, icon, orderNum)`.

### Room schema (`shared/data/core`)

- `IvyRoomDatabase` is at **version 130** (`exportSchema = true`, schemas exported
  to `shared/data/core/schemas/...`).
- Entities: `accounts`, `transactions`, `categories`, `settings`,
  `planned_payment_rules`, `users`, `exchange_rates`, `budgets`, `loans`,
  `loan_records`, `tags`, `tag_associations`.
- `TransactionEntity` columns: `accountId, type, amount, toAccountId, toAmount,
  title, description, dateTime, categoryId, dueDate, recurringRuleId,
  paidForDateTime, attachmentUrl, loanId, loanRecordId, isSynced, isDeleted, id`.
- DAOs are split into read (`*Dao`) and write (`Write*Dao`) interfaces.
- Migrations are explicit `Migration(N, N+1)` classes registered in
  `IvyRoomDatabase.migrations()`.
- `TransactionType` enum: `INCOME, EXPENSE, TRANSFER` (`shared/base`).

### Transaction persistence path

`Transaction` (domain) → `TransactionMapper.toEntity()` → `WriteTransactionDao.save()`
(upsert) → Room. Reads go `TransactionDao` → `TransactionMapper.toDomain()`.

`TransactionRepository` is the public API (`save`, `saveMany`, `findById`,
`findAll*`, `deleteById`, ...).

The legacy layer (`temp/legacy-code`) still constructs `LegacyTransaction`
(`com.ivy.base.legacy.Transaction`) and converts via
`LegacyTransaction.toDomain(mapper)` → entity → domain. Manual entry flows
through `EditTransactionViewModel` → `transactionRepo.save`.

### Dependency injection

Hilt (`@HiltAndroidApp`, `@HiltViewModel`, `@HiltWorker`).
`RoomDbModule`, `DatastoreModule`, `KtorClientModule`, `RemoteDataSourceModule`
in `shared/data/core/di`. Repositories are `@Inject constructor` classes
(factories/memos where memoization is needed).

### Reactive updates

`DataObserver` (singleton `MutableSharedFlow<DataWriteEvent>`) posts
`SaveAccounts`/`DeleteAccounts`/`SaveCategories`/`AllDataChange` events.
`AccountRepository` uses a memo that observes these events. The UI observes
account/transaction changes through the existing `WalletAccountLogic` /
`AccountDataAct` flows.

### Notifications / background

Existing infra: `NotificationService`, `IvyNotificationChannel`,
`TransactionReminderWorker` (`@HiltWorker` CoroutineWorker via WorkManager).
`IvyAndroidApp` implements `Configuration.Provider` with `HiltWorkerFactory`.

### Import / export

`BackupDataUseCase` (CSV + JSON backup/restore), `ExportCsvUseCase`,
`ReadCsvUseCase`, `CSVImporter`. Import-data feature uses these.

### Build config

- `compileSdk = 34`, `minSdk = 28`, `jvmTarget = 17`, Gradle 8.8.
- `ivy.feature` / `ivy.module` convention plugins apply Compose, Hilt,
  kotlinx-serialization, Room as needed.
- Tests use JUnit + Kotest matchers + Truth; unit tests run via
  `./gradlew testDebugUnitTest`.
- Lint (`lint-baseline.xml`) and detekt are configured.

### Existing SMS/notification code

None for financial SMS. The only SMS-adjacent code is the transaction-reminder
notification worker. **No `RECEIVE_SMS` permission exists today.**

### Android permissions (current)

`INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS`,
`RECEIVE_BOOT_COMPLETED`, `VIBRATE`, `WAKE_LOCK`, storage (legacy), etc.
No SMS permissions.

---

## 2. Existing transaction/account data model (summary)

| Concept | Type | Notes |
|---|---|---|
| Transaction variants | `Income` / `Expense` / `Transfer` | sealed; no fee/VAT fields |
| Money | `PositiveValue(amount, asset)` | `BigDecimal`-backed `PositiveDouble` |
| Account | `Account(name, asset, color, icon, includeInBalance, orderNum)` | no external identifiers |
| Category | `Category(name, color, icon, orderNum)` | |
| Metadata | `TransactionMetadata` | recurring/loan only |
| Entity type | `TransactionType { INCOME, EXPENSE, TRANSFER }` | stored as enum |

**Gap analysis for Ethiopian SMS:**

1. No way to record *fees/VAT/DRRF* separately from the principal amount.
2. No way to record *transaction provenance* (came from SMS, which provider,
   which reference).
3. No way to *link an Ivy account to an external bank/mobile-money identifier*
   (masked account suffix / phone).
4. No *deduplication key* for imported transactions.
5. No *merchant→category rule* store.
6. No representation of an *unknown/pending* debit awaiting classification.

These gaps are filled with **new entities/columns only**, behind proper Room
migrations, without altering existing columns or breaking existing rows.

---

## 3. Proposed SMS ingestion architecture

A new module **`shared/data/sms`** (Android library, `ivy.feature`) hosts the
entire feature. It depends on `shared/base`, `shared/data/core`,
`shared/data/model`, `shared/domain`, `shared/ui/navigation`, `temp/legacy-code`
(for account/transaction creation reuse) and exposes its services through Hilt.

Layering (top → bottom):

```
SMS_RECEIVED (BroadcastReceiver / WorkManager)
        │
        ▼
SmsIngestionCoordinator   (orchestrates the pipeline)
        │
        ├─ ProviderIdentifier  → FinancialProvider
        ├─ FinancialSmsParser (one per provider) → ParsedFinancialTransaction
        ├─ DeduplicationService (idempotency key)
        ├─ AccountMatcher      (external id → Ivy AccountId)
        ├─ TransactionClassifier (rules engine) → Ivy TransactionType + CategoryId
        ├─ TransferReconciler  (pair debits/credits into one Transfer)
        └─ IvyTransactionWriter (builds Ivy Transaction, persists via TransactionRepository)
```

All stages are suspend functions running on `DispatchersProvider.io`. No
network. No main-thread work. The pipeline is fully offline.

### New module: `shared/data/sms`

Package root: `com.ivy.sms`.

Sub-packages:
- `com.ivy.sms.model` — normalized models + provider enum + confidence.
- `com.ivy.sms.parser` — `FinancialSmsParser` interface + per-provider impls.
- `com.ivy.sms.ingest` — coordinator, dedup, account matcher, reconciler, writer.
- `com.ivy.sms.classify` — keyword/merchant/category rules engine.
- `com.ivy.sms.data` — Room entities/DAOs for SMS-specific tables.
- `com.ivy.sms.receive` — `BroadcastReceiver` + `SmsWorker` (WorkManager).
- `com.ivy.sms.di` — Hilt module.

### Why a new module

- Keeps Ivy's existing modules untouched (no risk to existing features).
- Clear boundary: SMS code cannot leak into transaction/account domain model.
- Matches Ivy's existing multi-module convention.

---

## 4. Provider parser architecture

```kotlin
interface FinancialSmsParser {
    fun canParse(message: SmsMessage): Boolean
    fun parse(message: SmsMessage): ParsedFinancialTransaction?
}
```

`SmsMessage` is a thin value object: `sender: String, body: String,
receivedAt: Instant, id: String?`.

`FinancialProvider` enum: `CBE, DASHEN, TELEBIRR, MPESA`.

Each provider gets its own parser class with **its own private regex set** —
never one giant regex. Provider identification is multi-signal:

1. Sender address (e.g. `CBE`, `DashenBank`, `telebirr`, `M-PESA`).
2. Distinctive phrases ("Thanks for Banking with CBE",
   "Thank you for using telebirr", "ethio telecom", Amharic markers).
3. Transaction-reference format (CBE none; Telebirr `DH..`, `DG..`, `DGS..`;
   Dashen `387LTWS...Wl`; M-PESA `UGI...`).
4. Provider-specific terminology / structure.

Parsers:
- `CbeSmsParser`
- `DashenSmsParser`
- `TelebirrSmsParser`
- `MpesaSmsParser` (Unicode/Amharic-aware, `Regex.UNICODE_CHARACTER_CLASS`).

A `ProviderParserRegistry` holds all parsers and selects the first whose
`canParse` returns true. Parsers are tolerant of extra whitespace,
capitalization, account-masking variations (`1**1964`, `1****1964`), and
mixed Amharic/English.

---

## 5. Transaction normalization model

```kotlin
data class ParsedFinancialTransaction(
    val provider: FinancialProvider,
    val transactionId: String?,
    val timestamp: Instant?,
    val type: FinancialTransactionType,   // INCOME, EXPENSE, TRANSFER, CASH_WITHDRAWAL, FEE, UNKNOWN_DEBIT, UNKNOWN_CREDIT
    val amount: BigDecimal,
    val currency: String,                 // "ETB"
    val fee: BigDecimal?,
    val vat: BigDecimal?,
    val disasterRecoveryFee: BigDecimal?,
    val totalAmount: BigDecimal?,
    val balanceAfter: BigDecimal?,
    val sourceAccountIdentifier: String?,  // masked
    val destinationAccountIdentifier: String?,
    val counterpartyName: String?,
    val merchantName: String?,
    val merchantId: String?,
    val description: String?,              // package/service name
    val rawMessageHash: String,            // SHA-256 of normalized body
    val confidence: ParseConfidence,       // HIGH / MEDIUM / LOW
)
```

`FinancialTransactionType` is a **parser-level** enum richer than Ivy's
`TransactionType` (adds `UNKNOWN_DEBIT`, `UNKNOWN_CREDIT`, `CASH_WITHDRAWAL`,
`FEE`). The writer maps these onto Ivy's three transaction types + a
pending/unknown flag (see §6).

`ParseConfidence` is set per parser branch (exact template match = HIGH,
structural fallback = MEDIUM, weak heuristic = LOW).

---

## 6. Deduplication strategy

Idempotency key, strongest signal wins, in priority order:

1. `provider + transactionId` (when present and non-empty).
2. `provider + rawMessageHash` (SHA-256 of normalized body).
3. `provider + timestamp + amount + accountIdentifier + type` fingerprint.

A new `SmsImportRecord` Room entity stores the key + the resulting Ivy
`TransactionId` + provenance. Before writing a transaction the coordinator
calls `DeduplicationService.alreadyImported(key)`; if present, it returns the
existing `TransactionId` and does **nothing** (idempotent).

`rawMessageHash` is computed on a **normalized** body (collapsed whitespace,
trimmed, lower-cased ASCII parts only) so trivial delivery differences do not
defeat dedup, while Amharic content is preserved in the hash bytes.

### Provenance stored

`SmsImportRecord(provider, transactionReference, rawMessageHash,
smsReceivedAt, dedupKey, importedTransactionId, status)`.

`status`: `IMPORTED`, `SKIPPED_DUPLICATE`, `SKIPPED_UNPARSEABLE`,
`PENDING_CLASSIFICATION`.

---

## 7. Transfer detection strategy

A parsed `TRANSFER` from a single SMS (e.g. "transferred from X to Y") is
written as an Ivy `Transfer` directly when **both** ends map to user accounts.

When only one end is a user account (inter-bank move), the
`TransferReconciler` looks for a matching counterpart SMS:

Matching signals (all weighted into a confidence score; deterministic):
- amount equality (within 0.01 ETB)
- timestamp proximity (≤ 10 min; configurable)
- complementary types (debit ↔ credit)
- counterparty/provider cross-reference ("from CBE", "to telebirr")
- destination identifier belongs to a configured user account

A match is created **only** when confidence ≥ threshold (HIGH). Amount-equality
alone never merges two transactions. When matched, the two single-leg
transactions are converted into one Ivy `Transfer` (the debit leg's account →
the credit leg's account) and the two `SmsImportRecord`s are linked via a
`TransactionMatch` row referencing both.

When a match is **not** found within the window, each leg is stored as its own
transaction (debit = `UNKNOWN_DEBIT`/expense pending; credit = income pending)
and a background reconciliation pass re-runs on the next SMS arrival to attempt
pairing.

---

## 8. Account matching strategy

New `AccountExternalIdentifier` entity links an Ivy `AccountId` to:

```kotlin
provider: FinancialProvider,
identifierType: EXTERNAL_ACCOUNT_SUFFIX | PHONE_SUFFIX,
// normalized: last 4 digits only — never full account/phone
normalizedSuffix: String,
ivyAccountId: UUID,
label: String?            // "CBE Main"
```

Matching: take the SMS account identifier, strip non-digits, take the **last 4
digits** as `normalizedSuffix`, look up by `(provider, normalizedSuffix)`.
Multiple configured accounts from the same provider are supported because the
suffix disambiguates them.

If no match → transaction is still created but left **pending** (no account) —
the user is asked once to map it. If the source account of an incoming transfer
maps to a user account, the transaction is reclassified from income → transfer.

**Full account numbers / phone numbers are never stored.** Only the 4-digit
suffix (already present in the masked SMS) is kept.

---

## 9. Categorization strategy

Deterministic, offline, rule-based. Rule hierarchy (highest priority first):

1. **Explicit user rule** (`MerchantCategoryRule` with `userOverride = true`).
2. **Learned merchant rule** (created from a user correction).
3. **Provider transaction semantics** (airtime → Airtime, package → Internet,
   "goods purchased" → Shopping, transfer → Transfer).
4. **Keyword/category rule** (English + Amharic keyword → category).
5. **Default category** (per provider/type, user-configurable).
6. **Unknown/pending** (no category; surfaces in review).

`MerchantCategoryRule(merchantPattern, categoryId, provider?, userOverride,
learnedFromTransactionId?)` is user-editable. Keyword rules cover:
"airtime"/"recharged"/"የአየር ሰዓት" → Airtime;
"package"/"Internet Package"/"ጥቅል" → Mobile Data;
"goods purchased" → Shopping;
"credited"/"received"/"ተቀብለዋል" → Income/Transfer-In.

No LLM is required for core ingestion. The classifier returns a
`ClassificationResult(categoryId, confidence, source)`.

---

## 10. Database changes

New Room entities (added to `IvyRoomDatabase` as additional `@Entity` classes,
version bumped 130 → 131 with migration `Migration130to131_SmsIntegration`):

1. `AccountExternalIdentifierEntity` (`account_external_identifiers`)
   — `(provider, identifierType, normalizedSuffix, ivyAccountId)`,
   unique index on `(provider, normalizedSuffix)`.
2. `SmsImportRecordEntity` (`sms_import_records`)
   — provenance + dedup key + linked Ivy transaction id.
   Unique index on `dedupKey`.
3. `MerchantCategoryRuleEntity` (`merchant_category_rules`)
   — merchant pattern → category, with `userOverride` + `learned` flags.
4. `TransactionMatchEntity` (`transaction_matches`)
   — links two `SmsImportRecord`s for a reconciled transfer.

These are **additive only**: no existing table or column is modified, so all
existing Ivy data remains valid. Each new entity has its own read/write DAO
following Ivy's split-DAO convention.

A new `SmsRoomDatabase` is **not** created; the entities are added to the
existing `IvyRoomDatabase` to share the migration story and the existing
`RoomDbModule` Hilt provisioning.

### Fee representation

Ivy's `TransactionMetadata` is a domain data class without a Room column set of
its own (it maps onto existing `TransactionEntity` columns). To preserve fees
without touching the existing transaction table (and risking the sealed
`Transaction` model), fees are stored in the **`SmsImportRecordEntity`** as
`fee`, `vat`, `drrf`, `totalAmount` doubles and surfaced in the UI as part of
the SMS provenance card. The Ivy transaction `amount` records the **principal**
(the merchant/transfer amount), so spending stats are not inflated by fees.

For `UNKNOWN_DEBIT`/generic debits where fees apply, the fee portion is stored
in the import record; the Ivy transaction holds the base amount. This is the
smallest backward-compatible extension that does not alter the sealed
`Transaction` hierarchy.

---

## 11. Android permission requirements

Added to `app/src/main/AndroidManifest.xml`:

- `android.permission.RECEIVE_SMS` — to receive financial SMS broadcasts.
- `android.permission.READ_SMS` — only for a one-time *back-fill* import
  (optional, user-initiated from settings). Not used for live ingestion.
- `android.permission.READ_PHONE_STATE` is **not** required (we do not need
  sender phone verification beyond the masked suffix).

Runtime permission is requested from the new SMS settings screen with a clear
explanation (per privacy requirements). On Android 14+ (compileSdk 34)
`RECEIVE_SMS` is a dangerous permission requiring runtime grant.

The `SmsReceiver` is registered with `android.provider.Telephony.SMS_RECEIVED`
intent filter and `android:exported="true"`.

---

## 12. Background-processing approach

Event-driven, not a long-running service:

1. `SmsReceiver` (BroadcastReceiver) receives `SMS_RECEIVED`, extracts
   sender/body/timestamp, and enqueues a one-shot `SmsWorker`
   (`@HiltWorker` CoroutineWorker, `OneTimeWorkRequest`) with a network
   constraint of **none** (fully offline).
2. `SmsWorker` runs the full pipeline via `SmsIngestionCoordinator` on `IO`.
3. On success it posts the result through `DataObserver`-style flow so the UI
   updates reactively if the app is open; if the app is closed, an optional
   low-priority notification is shown for *pending classification* items only.
4. A periodic `SmsReconcileWorker` (15-min `PeriodicWorkRequest`, expedited
   where possible) re-runs `TransferReconciler` over recent unmatched legs.

This mirrors Ivy's existing `TransactionReminderWorker` WorkManager pattern and
requires no foreground service. SMS arriving while the app is closed, offline,
or right after install are all handled because the BroadcastReceiver + WorkManager
persist the work across process death.

---

## 13. Testing strategy

Fixture-based parser tests (JUnit) covering **every** SMS format in the spec:

- **CBE**: incoming transfer, outgoing transfer, payroll/income, generic
  debit, debit variant, service fee + VAT + DRRF parsing, masked account
  variations (`1**1964`, `1****1964`), balance parsing.
- **Telebirr**: airtime received, airtime recharge, internet package, transfer,
  incoming bank transfer, merchant purchase, transaction references, fees/VAT.
- **M-PESA**: Amharic bundle purchase, Amharic airtime, incoming CBE transfer,
  incoming Dashen transfer, service fees, dates/times, Unicode handling.
- **Dashen**: incoming CBE transfer, outgoing Telebirr transfer, generic debit,
  service fee + VAT + DRRF.

Cross-cutting tests:
- duplicate SMS (same body reprocessed) → no duplicate transaction.
- same transaction received twice (debit + credit) → reconciled to one transfer.
- malformed / unknown / unsupported provider SMS → no transaction, no crash.
- missing transaction id, missing balance, account mismatch.
- multiple configured accounts (disambiguation by suffix).
- same amount but unrelated transactions → not merged.
- timezone / date parsing (ETC, 12h/24h, dd/MM/yyyy vs yyyy-MM-dd).
- decimal amounts + ETB thousands separator (`3,331.00`).
- capitalization / whitespace / punctuation tolerance.
- Amharic/English mixed messages.

Tests live in `shared/data/sms/src/test` (pure JVM, no Android needed for
parser/normalization/classifier logic) so they run in `testDebugUnitTest`.

---

## 14. Migration / backward compatibility strategy

- Room migration `130 → 131` (`Migration130to131_SmsIntegration`) creates the
  four new tables with `CREATE TABLE` only; no `ALTER` on existing tables.
- Existing transactions/accounts/categories are untouched and remain valid.
- Existing import/export (CSV/JSON backup) is preserved; SMS tables are
  optionally included in backup (gated behind a flag, default on) without
  breaking restore of older backups (missing tables are tolerated).
- The feature is **off by default** until the user enables it in settings and
  grants the SMS permission, so existing users see no behavior change on
  upgrade.

---

## 15. Security / privacy considerations

- SMS processing is **100% local**. No SMS body ever leaves the device.
- No external/AI API calls with SMS content (an optional AI classifier is a
  future enhancement, explicitly not required for core ingestion).
- Full SMS bodies are **not** logged. Debug logs redact account numbers,
  references, and amounts (`[CBE][amount=***][ref=****1234]`).
- Only the 4-digit masked suffix of accounts/phones is stored.
- A settings toggle disables ingestion entirely (and the BroadcastReceiver can
  be disabled at runtime).
- The SMS settings screen clearly explains *why* the permission is needed.
- Imported transaction provenance is visible to the user (provider + reference
  + "Imported from SMS") so the user can audit origin.
- No analytics/tracking that exposes financial data is introduced.

---

## Phasing

| Phase | Deliverable |
|---|---|
| 1 | This audit + plan document |
| 2 | Normalized transaction model + provider enum |
| 3 | SMS receiver + WorkManager infrastructure |
| 4 | CBE parser |
| 5 | Dashen parser |
| 6 | Telebirr parser |
| 7 | M-PESA parser |
| 8 | Account mapping (external identifiers) |
| 9 | Deduplication |
| 10 | Transfer reconciliation |
| 11 | Automatic categorization |
| 12 | User-correction / learning rules |
| 13 | UI / settings / review flow |
| 14 | Room migration 130→131 |
| 15 | Full regression testing |

No phase is marked complete while prior phases have unresolved failures.
