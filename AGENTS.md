# Ivy Wallet — Repository Notes

## Build environment
- JDK 21 required: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`
- Android SDK at `/opt/android-sdk` (android-34 + build-tools;34.0.0).
- Gradle builds are long; run full `assembleDebug` in the background and poll
  the log file. Foreground terminal commands are capped at ~1080s.
- Paparazzi screenshot tests need `ANDROID_HOME=/opt/android-sdk` exported,
  otherwise they fail with "Missing platform version 34".
- Network: the cloud environment must allow `dl.google.com` (SDK + Google
  Maven) and `jitpack.io`.

## Architecture (key extension points)
- Room DB: `shared/data/core/.../com/ivy/data/db/IvyRoomDatabase.kt` — version
  is now **132**. Migrations listed in `migrations()`. Schema exported to
  `shared/data/core/schemas/com.ivy.data.db.IvyRoomDatabase/<ver>.json`.
- Migration 131→132 adds `balance_observations` table (CREATE TABLE only,
  additive). `BalanceObservationEntity`/`BalanceObservationDao` live in
  `com.ivy.data.db.sms`. Baseline entries added for `ClassNaming`,
  `MagicNumber` (131/132), `DataClassDefaultValues` (matching the
  130→131 pattern).
- DAOs provided in `shared/data/core/.../com/ivy/data/di/RoomDbModule.kt`.
- Sealed `Transaction` model lives in `shared/data/model`; do NOT add fee
  fields to it — keep fee breakdown in a side table (see sms_import_records).
- Module boundary: `sms → core` is one-way. SMS entities/DAOs live in
  `com.ivy.data.db.sms` (core) so Room can see them; ingest logic lives in
  `shared/data/sms` (`com.ivy.sms.*`).

## Simplification pass (Dec 2026): read this first
The fork was cut down to what the owner wants: Ivy's UI + automatic tracking
from Ethiopian bank SMS. Removed: Firebase (Crashlytics sent data to the
original Ivy project; `google-services.json` deleted, `sendToCrashlytics` now
logs via Timber), `feature/poll` (Firestore), `feature/disclaimer` +
`LegalRepository` (blocking startup screen), vote/rate-us home cards, the old
4-screen SMS UI and the 10-class SMS ingest pipeline, 89 unused strings, the
two long SMS design docs. Default currency is ETB (`getDefaultFIATCurrency`).

## Bank SMS (see `docs/sms.md`)
- `shared/data/sms` (`com.ivy.sms`): parsers (unchanged, tested) +
  `SmsImporter` (whole pipeline), `Categorizer` (keywords, pure Kotlin),
  `SmsInbox`, `SmsSettings` (SharedPreferences), `SmsNotifier`,
  `receive/SmsReceiver` + `SmsWorker`.
- `feature/sms-finance`: `SmsSetupScreen` (first-run wizard) and
  `CategorizeScreen` ("What was this?"). Routes: `SmsSetupScreen`,
  `CategorizeScreen` in `Screens.kt`.
- Onboarding: fresh user → currency → default categories → Main →
  `SmsSetupScreen`. Restored backups skip it.
- Setup does NOT import past SMS (owner feedback: history without full context
  went negative and asked too much). It only sets `Opening balance` per
  account + `Cash on hand`. Transactions come from live SMS only.
- ATM/cash withdrawal → `SmsImporter.validate` turns the debit into
  `CASH_WITHDRAWAL` → Ivy `Transfer` bank → Cash (from = amount + fee,
  to = amount). Also a bare UNKNOWN_DEBIT with fees, no counterparty and a
  round (×100) amount: real CBE ATM/branch SMS look like that ("debited with
  ETB 4016.8 including Service charge ETB14.00ETB0.70 and VAT(15%) ETB2.10";
  fixtures `Cbe.ATM_WITHDRAWAL`/`BRANCH_WITHDRAWAL`; the "including" fees are
  read by `SmsParseUtils.extractIncludedFees`, also used by Dashen, whose
  format is ASSUMED to match CBE: `Dashen.ASSUMED_ATM_WITHDRAWAL` is not real). Fix-ups:
  `undoCashWithdrawal` ("Not cash" notification button) and
  `markCashWithdrawal` ("Cash withdrawal" chip). Notes: `SmsImporter.noteOf`
  (SMS "Reason:/Remark:…"), `addNote(recordId, note)` (notification reply via
  `SmsNotificationReceiver`, or the note field in `CategorizeScreen`).
- Fees: amounts include them (balances match); the breakdown lives in
  `sms_import_records` (fee/vat/drrf/totalAmount) and is shown, never
  re-counted, by `SmsImporter.feesByMonth` → `SmsFeesScreen` (Settings →
  Bank fees & taxes). The user note is kept in
  `sms_import_records.description` so a later note replaces it.
- `SmsNotifier.notifyImported` posts one notification per imported SMS
  (id from the record id); channels `SMS_CATEGORY` (asks) and
  `SMS_IMPORTED` (quiet) in legacy `IvyNotificationChannel`.
- Titles: `SmsTitles` (`SmsImporter.titleOf` delegates): cleaned company
  names (brand after `PLC`), title case for ALL CAPS/lower names, "To/From X",
  `Airtime top-up`, `Payment` / `Money received` for bare debits/credits.
  Tests assert these titles (E2E: "To Etenesh Asefa", "Shoa Supermarket").
- "What was this?": a category applies to ONE transaction;
  `categorize(..., remember = true)` (the "Always use this for X" checkbox,
  default on for shops, off for people) learns the rule and applies it to
  the other waiting ones. `Pending.who/isPerson/similar`; persons are marked
  by `sms_import_records.counterpartyName` (= the normalized key).
- telebirr merchant regex accepts any "for <purpose> from <id> - <name>"
  (real "for Service Fee" cinema SMS: `Telebirr.MERCHANT_SERVICE_FEE`).
  `SmsCategory.ENTERTAINMENT` (cinema, movie, …).
- Own-account transfers: `OwnTransfers` (internal, built inside
  `SmsImporter`) pairs a debit and a credit in DIFFERENT providers, same amount
  (principal or total), within 10 min, into one `Transfer` (debit's id; the
  credit's Income is deleted and its record points at the transfer).
  `Result.Imported.ownTransfer`; `splitOwnTransfer` = "Not a transfer"
  (`ACTION_NOT_TRANSFER`). `undoCashWithdrawal` only touches transfers to Cash.
  Balance sync in `SmsWorker` uses `accountFor(provider)` (not the transfer's
  from-account) and `SmsImporter.timeOf`.
- `Result.Unreadable(provider)` → `SmsNotifier.unreadable` (Share button).
  `WeeklySummary` + `SmsWeeklyWorker` (`schedule()` from `RootViewModel` and
  setup; WorkManager may be uninitialized in tests, caught). Channel
  `SMS_WEEKLY`. Robolectric: Ivy's balance ignores future-dated transactions,
  so date test SMS in the past.
- One Ivy account per provider (`account_external_identifiers`, suffix `*`).
  Dedup key `provider:reference|hash` in `sms_import_records`; status
  `IMPORTED` / `NEEDS_CATEGORY`. Learned answers in `merchant_category_rules`
  keyed by the normalized merchant/counterparty (`Categorizer.merchantKey`).
- Amounts include fees (`SmsImporter.totalOf`). Live SMS carrying a balance
  sync the account (`Balance sync` txn) if it is the newest SMS for it.
- `ProviderParserRegistry` tries parsers most-specific first (telebirr, CBE,
  M-PESA, Dashen) and falls through if `parse` returns null; Dashen's
  structural `canParse` used to steal telebirr transfers from sender "127".
- DB schema unchanged (v132); no migration needed. `transaction_matches` and
  `balance_observations` tables are now unused.
- Tests: parser tests, `SmsDateTest`, `CategorizerTest`, `SmsImporterTest`
  (mockk fakes; mockk passes value-class args unwrapped, see `uuid()`
  helper), `SmsFuzzTest`. Full-app: `app/src/test/.../wallet/sms/`
  (`SmsEndToEndTest`: Robolectric `sdk=34` + `HiltTestApplication` + real
  Room; fake inbox via `FakeSmsProvider` on authority `sms`; corpus from
  `SmsCorpusGenerator`). Pump the main looper (`waitUntil`) for
  `viewModelScope` work. Screenshots: `SmsScreensPaparazziTest` (screens are
  split into stateless `SmsSetupContent` / `CategorizeContent`). E2E
  `every new SMS after setup keeps the balance exact` sets up on 70% of the
  corpus and replays the rest through the worker; the corpus has CBE +
  Dashen ATM templates (`BankEvent.toCash`).
- `@HiltWorker` needs `androidx.hilt:hilt-compiler` (`hilt-androidx-compiler`
  in the `ivy.hilt` convention plugin); it was missing, so WorkManager could
  not create `SmsWorker` (or `TransactionReminderWorker`).
- SMS dates: `SmsParseUtils.extractDateTime` keeps the time of day (used to
  drop it); `SmsImporter.timeOf` never dates a transaction after arrival.
- Module boundary: `sms → core` is one-way; SMS entities/DAOs live in
  `com.ivy.data.db.sms` (core) so Room sees them.
- Sealed `Transaction` model: do NOT add fields to it.
- Parsers use `setOf(RegexOption.X, RegexOption.Y)` (no `or` operator).

## Lint gotchas
- `RECEIVE_SMS`/`READ_SMS` permissions require
  `<uses-feature android:name="android.hardware.telephony" required="false"/>`.
- App module has a `lint-baseline.xml`; new app errors must be fixed, not
  baselined.

## Detekt (CI gate: `./gradlew detekt`)
- Config: `buildSrc/src/main/kotlin/ivy.detekt.gradle.kts`; baseline at
  `config/detekt/baseline.yml`. Fix new code; baseline only legacy code.
- `detektBaseline` task is broken (AGP 8.5). To generate entries manually:
  temporarily set `txt.required.set(true)`, run detekt, convert each
  `Rule ... Signature=SIG` line into `<ID>Rule:SIG</ID>`, then revert.
- Avoid `detektFormat` (rewrites 280+ files repo-wide).
- Rules that bite new code: `ReturnCount` (max 2), `NoImplicitFunctionReturnType`,
  `ModifierMissing` (screens take `modifier: Modifier = Modifier`),
  `MultipleEmitters` (one root layout per composable), unstable `List` params
  (use `ImmutableList`), `mutableIntStateOf`, `DataClassDefaultValues`,
  `DataClassTypedIDs` (suppress for UI models with raw UUID), max line 120,
  `MagicNumber` (suppress on color enums).
- When a composable gets a trailing `modifier` param, call sites that used a
  trailing lambda for `onClick` must name it (`onClick = {}`).

## Security notes (still valid)
- `docs/security-audit.md`: earlier audit (class names refer to the old SMS
  design). Cleartext traffic off, unused permissions removed, Ktor body
  logging off, no sensitive Timber logs, debug signing password via env vars.
- SMS: amount guard (0 < amount <= 1e9) in `SmsImporter.parse`; CBE parser
  requires a CBE marker; only normalized merchant keys stored, never full
  account numbers.
- CI: `ci-actions` modules need a Java 17 toolchain; exclude if missing.
- Validation (Dec 2026): 489 debug unit tests pass (21 modules), detekt green,
  lintDebug green, assembleDebug succeeds.
- The simplification + SMS work was merged into `main` on 2026-12-10
  (BetelAddisu/ivy-wallet#1). The owner tested the APK on a real phone: setup
  balances were right. Live-SMS notes/ATM/fees await a first real transaction.
- GitHub Actions does not run on this fork (no workflow runs, no checks):
  run `detekt`, `testDebugUnitTest`, `lintDebug` and `assembleDebug` locally
  (6 GB heap) before merging.
