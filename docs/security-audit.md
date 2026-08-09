# Security Audit — Ethiopian SMS Finance Integration

Scope: the SMS ingestion feature in `shared/data/sms`, `feature/sms-finance`,
and the supporting Room entities in `shared/data/core`. This audit was performed
against commit `f52e5a9` (financial-setup wizard + balance observations) and
the security hardening applied in this change.

The audit covers data storage, network, permissions, parsing, logging, and
residual risk. Findings are rated **Critical / High / Medium / Low / Informational**.

---

## 1. Executive summary

The SMS finance pipeline is **offline-first and local-only**. No SMS body,
account number, or transaction content is ever transmitted over the network.
Raw SMS bodies are **not persisted** — only a SHA-256 hash and structured,
masked fields (4-digit account/phone suffixes) are stored.

No Critical or High findings. Two Medium findings were fixed in this change:

| # | Finding | Rating | Status |
|---|---------|--------|--------|
| F1 | Amount validation gap — zero/huge amounts reached the writer | Medium | **Fixed** |
| F2 | CBE `canParse` too broad — spoofed SMS could be mis-attributed | Medium | **Fixed** |
| F3 | `accountSuffix` leaked prefix digits for masked Dashen accounts | Medium | **Fixed** |
| F4 | `SmsReceiver` uses `runBlocking` on the main thread | Low | Accepted (documented) |
| F5 | No Room database encryption | Informational | Accepted (documented) |
| F6 | Crashlytics active in the app (pre-existing) | Informational | Verified isolated |
| F7 | `usesCleartextTraffic="true"` (pre-existing) | Informational | Accepted (documented) |

---

## 2. Data storage

### 2.1 What is stored

| Entity | Sensitive fields stored | Notes |
|--------|------------------------|-------|
| `SmsImportRecordEntity` | `counterpartyName`, `merchantName`, `description`, `rawMessageHash`, `transactionReference` | No raw SMS body. `rawMessageHash` is SHA-256. Account identifiers are 4-digit suffixes only. |
| `AccountExternalIdentifierEntity` | `normalizedSuffix` (4 digits) | Never a full account/phone number. |
| `BalanceObservationEntity` | `accountSuffix` (4 digits), `balance` | Balance is the observed value from the SMS. |
| Ivy `Transaction` | `amount`, `title`, `description`, `categoryId` | Standard Ivy transaction. Description carries `ref: <id>`. |

`counterpartyName`/`merchantName` are personal data but are **necessary** for
the feature (merchant-rule learning, review queue, transfer reconciliation).
They are stored locally and never exported beyond the device unless the user
uses Ivy's existing export feature.

### 2.2 What is NOT stored

- The raw SMS body — only its SHA-256 hash (`SmsParseUtils.messageHash`).
- Full account numbers — only the unmasked tail (≤4 digits, see §4.3).
- Full phone numbers — only the last 4 digits (`phoneSuffix`).
- Sender PDU metadata beyond the display sender.

### 2.3 Database encryption (F5)

Room uses standard unencrypted SQLite in the app's private data directory.
`AndroidManifest.xml` sets `allowBackup="false"`, which prevents the DB from
being included in `adb backup` or cloud backup.

**Residual risk:** on a rooted device, or with `adb backup` enabled via
debugging, the DB file could be extracted. SQLCipher would mitigate this but
requires migrating the existing Ivy database (high risk to existing users and
data integrity). The trade-off is documented and accepted for a personal
finance app with `allowBackup="false"`.

**Recommendation (future):** evaluate `androidx.sqlite.SupportSQLiteDatabase`
with SQLCipher as an opt-in setting once the migration path is validated.

---

## 3. Network

The SMS pipeline makes **zero network calls**. Verified by inspection:

- `SmsReceiver`, `SmsWorker`, `HistoricalScanWorker`, `SmsReconcileWorker` —
  no HTTP clients, no `OkHttp`/`Retrofit`/`HttpURLConnection` usage.
- `SmsIngestionCoordinator`, `DeduplicationService`, `IvyTransactionWriter`,
  `AccountMatcher`, `TransactionClassifier`, `TransferReconciler` — pure
  local Room/DataStore operations.
- All four parsers (`Cbe`, `Dashen`, `Telebirr`, `Mpesa`) — regex/string
  operations only.

**No SMS content is sent to any server or AI API.** This satisfies the
privacy requirement that parsing work completely offline.

Pre-existing Ivy code (exchange-rate API) makes HTTPS calls elsewhere; those
are outside the scope of this feature and unchanged.

---

## 4. Parsing and input validation

### 4.1 Amount sanity check (F1 — Fixed)

**Before:** `IvyTransactionWriter` called `PositiveDouble.unsafe(parsed.amount.toDouble())`.
For a zero or negative amount this throws `ExactError`, caught by
`SmsWorker.doWork`'s catch block → `Result.retry`/`Result.failure`. The
transaction was silently lost; a malformed SMS could also produce a
non-finite `Double`.

**After:** `SmsIngestionCoordinator.isAmountSafe()` rejects amounts that are
zero, negative, non-finite, or exceed `MAX_AMOUNT_ETB` (1 × 10⁹ ETB) **before**
any persistence. Such messages return `IngestionResult.Unsupported` and are
logged with redaction. The upper bound is generous enough that legitimate
transactions never fail while a spoofed SMS cannot inject a catastrophic amount.

The amount regex in `SmsParseUtils.extractAmount` (`[0-9][0-9,]*(?:\.\d+)?`)
cannot match a leading minus sign, so negative amounts cannot be parsed from
SMS text — the guard is defense-in-depth.

### 4.2 CBE provider attribution (F2 — Fixed)

**Before:** `CbeSmsParser.canParse` returned `true` for any message containing
`"Dear "` + `"account"` + (`ETB`/`credited`/`debited`/`transferred`). This is
generic enough to match many banks' SMS, so a non-CBE or spoofed message could
be mis-attributed to CBE.

**After:** `canParse` now requires at least one CBE-specific marker
(`"Banking with CBE"` or `"Commercial Bank of Ethiopia"`) in addition to the
structural signals, unless the sender itself identifies CBE. This narrows the
false-positive surface while still recognizing all supplied CBE fixtures.

### 4.3 Account suffix leakage (F3 — Fixed)

**Before:** `accountSuffix("5387****011")` returned `"7011"` — it concatenated
all digits (prefix + suffix) and took the last 4, leaking prefix digits and
producing a suffix that would never match a user-configured `"011"`.

**After:** `accountSuffix` now prefers the digit run *after* the last block of
asterisks (the unmasked tail). `"5387****011"` → `"011"`, `"1**1964"` →
`"1964"`. For unmasked full numbers it falls back to the last 4 digits. This
both fixes matching correctness and ensures no more than the unmasked tail is
ever stored.

### 4.4 URL / receipt handling

The parsers do **not** extract, store, or open URLs found in SMS bodies. A
malicious URL in a message (e.g. a phishing link) has no effect on parsing
and is never surfaced to the user as a clickable element. Verified by test
(`MALICIOUS_URL_SMS`).

### 4.5 Oversized and malformed input

- `HistoricalSmsScanner.MAX_BODY_LENGTH` caps the body read from the inbox.
- Parsers tolerate very long input and garbage Unicode without throwing
  (verified by `OVERSIZED_SMS` and `MALFORMED_UNICODE` tests).
- A malformed CBE message missing key fields yields `null` rather than a
  partially-fabricated transaction (verified by `MALFORMED_CBE`).

---

## 5. Permissions and broadcast security

### 5.1 Permissions declared

```xml
<uses-permission android:name="android.permission.RECEIVE_SMS" />
<uses-permission android:name="android.permission.READ_SMS" />
<uses-feature android:name="android.hardware.telephony" android:required="false" />
```

`RECEIVE_SMS`/`READ_SMS` are the standard, minimal permissions for SMS
ingestion. `telephony required="false"` allows installation on devices
without a cellular radio (tablets). These are runtime permissions; the
feature is OFF until the user explicitly enables it and grants permission.

### 5.2 BroadcastReceiver export

`SmsReceiver` is `exported="true"` (required to receive system SMS broadcasts)
but guarded by `android:permission="android.permission.BROADCAST_SMS"`, which
means **only the Android system can deliver broadcasts to it**. A third-party
app cannot inject a fake `SMS_RECEIVED` intent. This is the documented
Android-recommended pattern.

The intent-filter `priority="999"` is high but harmless on modern Android
(the platform ignores `abortBroadcast` for `SMS_DELIVER` on Android 4.4+).

### 5.3 Historical inbox scan

`HistoricalSmsScanner` reads via `ContentResolver.query("content://sms/inbox")`
with a fixed integer `LIMIT` (not user input) and a projection array. There is
no `WHERE` clause with user-controlled args, so there is no SQL-injection
surface. The scan only runs when the user has enabled ingestion.

---

## 6. Logging

The SMS pipeline uses **Timber**, which writes to local logcat only. No SMS
content is sent to Crashlytics (verified: Crashlytics is only invoked in
`RootActivity` for browser-intent failures, outside the SMS path).

`SmsIngestionCoordinator.redact()` produces log lines of the form:

```
[SMS][tag][provider=CBE][amount=***][ref=DH30****]
```

No full message body, no full account number, and no full transaction
reference (only a 4-char prefix) appear in logs.

**Residual risk:** logcat on a rooted device could still reveal the redacted
prefixes. This is accepted for a personal app; production builds could strip
Timber logging entirely via a build flag.

---

## 7. Background processing and lifecycle

- `SmsReceiver` enqueues `SmsWorker` (WorkManager) for every `SMS_RECEIVED`,
  so the receiver returns quickly and processing happens off the main thread.
- `HistoricalScanWorker` and `SmsReconcileWorker` are persisted by WorkManager
  and retried across process death; both check `isEnabledAsync()` before
  running, so a disabled feature never processes SMS.
- All processing is idempotent (deduplication by SHA-256 hash + provider
  reference), so retries never create duplicate transactions.

### 7.1 `runBlocking` in `SmsReceiver` (F4 — Low, accepted)

`SmsIngestionEnabledProvider.isEnabled()` uses `runBlocking` to read DataStore
synchronously, because `BroadcastReceiver.onReceive` cannot be suspending.
After the first load, DataStore caches in memory and the read is fast; the
risk is an ANR if the very first SMS arrives at process cold start before
DataStore has warmed. This is a known tradeoff of the BroadcastReceiver
contract.

**Mitigation considered:** a cached in-memory `Boolean` updated by a warm-up
flow, with `SharedPreferences` as a synchronous fallback. Not implemented in
this phase to avoid adding a second source of truth for the enabled flag.
Documented for a future hardening pass.

---

## 8. Transfer reconciliation and deduplication

- **Deduplication:** primary key is the provider transaction reference; the
  SHA-256 message hash is the second-line key. Receiving the same SMS twice
  (or reprocessing after restart) is a no-op.
- **Transfer reconciliation:** `TransferReconciler` uses a confidence score
  (amount, time proximity, type, counterparty, owned-account match) and only
  merges when the score exceeds `HIGH_MATCH_THRESHOLD`. Transactions are
  **never** merged solely because amounts are equal. This prevents false
  merges of unrelated same-amount transactions.

---

## 9. Firebase keys and pre-existing settings

- `google-services.json` contains Google's public Android API keys, which are
  designed to be embedded in the APK and are not secret leaks. No action.
- `usesCleartextTraffic="true"` (F7) is a pre-existing Ivy setting that
  permits HTTP traffic. The SMS pipeline does not use the network, so this
  does not affect the feature. Changing it globally risks breaking existing
  Ivy HTTP endpoints and is out of scope.
- Crashlytics (F6) is a pre-existing Ivy dependency. It is not invoked from
  any SMS code path. SMS exceptions are caught in `SmsWorker.doWork` before
  they could reach a global crash handler.

---

## 10. Tests added

`SmsSecurityTest` (13 tests) covers:

- spoofed CBE without CBE marker → not mis-attributed
- non-financial SMS → never parsed
- oversized SMS → no crash
- malformed Unicode → no crash
- malformed CBE → null, no fabrication
- malicious URL → not opened, amount sane
- zero amount → parsed as zero (rejected downstream)
- huge amount → parsed verbatim, exceeds cap
- invalid timestamp → no crash, no fabricated date
- identical message → identical dedup hash
- whitespace variation → stable dedup hash
- `accountSuffix` → returns unmasked tail, never full number
- `phoneSuffix` → never more than 4 digits

All 45 SMS module tests pass; detekt passes.

---

## 11. Residual risk summary

| Risk | Likelihood | Impact | Mitigation |
|------|-----------|--------|------------|
| Spoofed SMS injects fake transaction | Low (requires matching a configured account suffix) | Medium (false income/expense) | CBE marker required; amount cap; account-matching gate |
| DB extracted on rooted device | Low | Medium | `allowBackup="false"`; SQLCipher deferred |
| ANR on cold-start SMS | Low | Low | `runBlocking` read; documented |
| Logcat leaks redacted prefixes | Low | Low | Timber local only; prefixes only |
| Provider template change breaks parsing | Medium | Low (returns null) | Parsers tolerant; unknown → review queue |

The feature is safe for personal use. The two medium-severity input-validation
gaps (amount, CBE attribution) and the suffix-extraction bug have been closed.
