# Ivy Wallet — Repository Notes

## Build environment
- JDK 21 required: `export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`
- Android SDK at `/opt/android-sdk` (android-34 + build-tools;34.0.0).
- Gradle builds are long; run full `assembleDebug` in the background and poll
  the log file. Foreground terminal commands are capped at ~1080s.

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

## Ethiopian SMS integration (added)
- New module `shared/data/sms` (`com.ivy.sms.*`): parsers, ingest pipeline,
  WorkManager receiver. Registered in `settings.gradle.kts` and
  `app/build.gradle.kts`.
- Design doc: `docs/ethiopian-sms-finance-integration.md`.
- Parsers use `setOf(RegexOption.X, RegexOption.Y)` — Kotlin's `RegexOption`
  has no `or` operator.
- Tests use Kotest assertions + JUnit4; fixtures in
  `shared/data/sms/src/test/.../SmsFixtures.kt`.

## Lint gotchas
- `RECEIVE_SMS`/`READ_SMS` permissions require
  `<uses-feature android:name="android.hardware.telephony" required="false"/>`
  or lint fails with `PermissionImpliesUnsupportedChromeOsHardware`.
- App module has a `lint-baseline.xml`; new app errors must be fixed, not
  baselined.

## Detekt (CI gate: `./gradlew detekt`)
- Config: `buildSrc/src/main/kotlin/ivy.detekt.gradle.kts`; baseline at
  `config/detekt/baseline.yml`. CI fails on any non-baselined weighted issue.
- `detektBaseline` task is broken (AGP 8.5 + detekt task-dependency bug). To
  generate baseline entries manually: temporarily set `txt.required.set(true)`
  in the reports block, run `./gradlew detekt`, parse each line
  `Rule - [N/N -] [entity] at path:line:col - Signature=SIG` into
  `<ID>Rule:SIG</ID>` (XML-escape `&<>`), append before `</CurrentIssues>`,
  then revert the reports block. The txt `Signature=` is detekt's exact
  internal signature and matches the baseline format verbatim.
- Ivy baselines formatting rules too (490 Wrapping, ArgumentListWrapping,
  MaxLineLength, MultiLineIfElse, NoUnusedImports, etc.) — baselining is the
  established pattern, not fixing, for pre-existing/working code.
- `detektFormat` auto-fixes formatting across the ENTIRE repo (280+ files)
  and cannot be scoped to one module. It also breaks baseline matching
  mid-run (autoCorrect changes signatures). Avoid it; prefer baselining for
  committed code. If run, reset non-target files with
  `git diff --name-only | grep -v '<intended>' | xargs git checkout --`.
- Screen composables must be `BoxWithConstraintsScope` extensions (e.g.
  `fun BoxWithConstraintsScope.SmsFinanceScreen()`) to match Ivy's
  `IvyScaffold`/`Column` wrapper convention — avoids ModifierMissing.
- UI state data classes with raw `UUID` fields are baselined for
  `DataClassTypedIDs` (mirrors Ivy's Account/Budget/Category entities).
- Constants at top level must be PascalCase (TopLevelPropertyNaming rule).

## Financial setup phase (added)
- `feature/sms-finance` now has `FinancialSetupScreen` + `FinancialSetupViewModel`
  (wizard: Welcome → Permission → Scanning → Review accounts → Cash → Manual
  accounts → Summary → Done). Wired via `IvyNavGraph` + `Screens.kt`.
- `SmsIngestionCoordinator` persists a `BalanceObservationEntity` for every
  SMS that carries a balance (privacy: only 4-digit suffix stored).
- `HistoricalScanWorker` guards on `enabledProvider.isEnabledAsync()` so
  rescan never runs when ingestion is disabled.
- Detekt conventions for new UI code: stage composables with unused params —
  remove the param rather than suppress (cleaner). Top-level composable with
  >12 params → `@Suppress("LongParameterList")`. UI-state data classes with
  raw `UUID` → `@Suppress("DataClassTypedIDs")`. `MultiLineIfElse` requires
  braces on every branch (no `else it`).

## Security audit phase (added)
- `docs/security-audit.md` documents the full security review of the SMS
  pipeline (data storage, network, permissions, parsing, logging, residual risk).
- **Fixed (F1):** `SmsIngestionCoordinator.isAmountSafe()` rejects zero,
  negative, non-finite, and >1e9 ETB amounts before persistence
  (`MAX_AMOUNT_ETB` companion const). Was: `PositiveDouble.unsafe` threw and
  silently lost the transaction.
- **Fixed (F2):** `CbeSmsParser.canParse` now requires a CBE-specific marker
  (`"Banking with CBE"` / `"Commercial Bank of Ethiopia"`) in addition to
  structural signals, reducing spoofed-SMS false positives.
- **Fixed (F3):** `SmsParseUtils.accountSuffix` now takes the digit run
  *after* the last asterisk block (unmasked tail) — `"5387****011"` → `"011"`
  (was `"7011"`, leaking prefix digits and breaking matching).
- **Accepted (F4):** `SmsIngestionEnabledProvider.isEnabled()` uses
  `runBlocking` (BroadcastReceiver can't be suspend); documented ANR risk on
  cold-start SMS.
- SMS tests: 45 total (was 32); 13 new in `SmsSecurityTest` covering spoofed,
  malformed, oversize, zero/huge amount, invalid date, URL, Unicode, dedup.
- Detekt: the `ReturnCount` rule limits functions to 2 returns — write
  boolean guards as a single `return a && b && c` expression.

## Full repository security audit phase (added)
- Extends the SMS audit to the entire inherited Ivy Wallet codebase (48 modules).
- Full findings in `docs/security-audit.md` §12.
- **Fixed (R1):** Removed `android:usesCleartextTraffic="true"` — all network
  endpoints already use HTTPS; now enforced app-wide (defaults false on API 28+).
- **Fixed (R2-R7):** Removed 6 unused Android permissions — `ACCESS_FINE_LOCATION`,
  `ACCESS_COARSE_LOCATION`, `DISABLE_KEYGUARD`, `WAKE_LOCK`, `SET_ALARM`,
  `RECEIVE_BOOT_COMPLETED`, `VIBRATE`. Reduces permission surface; none were
  referenced in any Kotlin code.
- **Fixed (R8):** `CalcIncomeExpenseAct` was logging full `AccountEntity`
  (account name + balance) via Timber — changed to log only `id=${acc.id}`.
- **Fixed (R9):** Ktor client was `LogLevel.BODY` + `Timber.d` — logged full
  HTTP request/response bodies to logcat. Changed to `LogLevel.NONE`.
- **Mitigated (R10):** Debug signing password was hardcoded in
  `app/build.gradle.kts` — now reads `DEBUG_STORE_PASSWORD`/`DEBUG_KEY_PASSWORD`
  env vars (with old value as fallback). `debug.jks` is still in git history;
  rotate recommended in a future history rewrite.
- **Verified:** GitHub backup feature (which uploaded encrypted DB to a GitHub
  repo via PAT) is fully disabled by `DisableGitHubAutoBackupMigration` — no app
  code reads `GITHUB_PAT` anymore.
- **Verified:** No WebView, no `Runtime.exec`, no reflection on untrusted input,
  no deserialization, no custom TrustManager anywhere in the codebase.
- **Verified:** All Room DAOs use bound parameters (no SQL injection); no
  destructive migration fallback.
- **Accepted:** No SQLCipher DB encryption (personal app; `allowBackup="false"`).
  29 `printStackTrace()` calls in legacy code (logcat only, low severity).
- CI: Java 17 toolchain required by `ci-actions` modules; if unavailable, exclude
  them: `-x :ci-actions:*:test -x :ci-actions:*:compileTestJava`.
- Validation: 818 tests pass, detekt green, lint green, assembleDebug succeeds.
