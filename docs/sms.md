# Bank SMS: how it works

Ivy reads Ethiopian bank / mobile-money SMS (CBE, Dashen, telebirr, M-PESA)
and turns them into accounts and transactions. Everything runs on the phone.
Nothing is uploaded.

## First run

![Setup steps and the "What was this?" screen](sms-screens.png)

Onboarding → pick currency → **Set up from SMS** (`SmsSetupScreen`):

1. Ask for `READ_SMS` + `RECEIVE_SMS` (+ notifications on Android 13+).
2. Read the last 180 days of the inbox (`SmsInbox`) and parse it.
3. Show one account per provider with its **current balance**: the newest
   balance an SMS states, plus any later SMS that state none (e.g. telebirr
   airtime recharges). Editable, can be unticked.
4. Ask "How much cash do you have?"
5. Show the net worth → **Looks right, start**:
   - imports every parsed SMS as a transaction,
   - adds an `Opening balance` transaction (dated just before the first SMS)
     so each account ends up at the confirmed balance,
   - creates a `Cash` account with the cash amount,
   - turns on live import.

Skipped it? Home shows a "Set up from your bank SMS" card. Settings → Bank SMS
can re-run it any time (it's idempotent: duplicates are skipped and the
opening balance only corrects the difference).

## Every new SMS

`SmsReceiver` → `SmsWorker` → `SmsImporter.import()`:

parse → validate amount → skip duplicates (`provider:reference`) →
account for that provider (auto-created, one per provider) → category →
save.

- Amount = what left the account, **including fees/VAT** (so balances match).
- If the SMS states the new balance, the account is synced to it
  (`Balance sync` transaction) so missed SMS can't make the net worth drift.
- "You received ETB 5 airtime" is phone credit, not money, so it's ignored.
- The time printed in the SMS is used (Addis Ababa time, with the time of
  day), unless it is missing or later than the SMS arrived.
- `SmsWorker` is a `@HiltWorker`: it needs `androidx.hilt:hilt-compiler`
  (added to the `ivy.hilt` convention plugin). Without it WorkManager can't
  create the worker and live import silently does nothing.

## Categories

`Categorizer` (pure Kotlin, unit-tested):

1. **The user's earlier answer** for the same merchant/person (stored in
   `merchant_category_rules`) wins.
2. Keywords (English + Amharic): airtime / ethio telecom / packages →
   *Airtime & Data*, ride/fuel → *Transport*, supermarket → *Groceries*,
   pharmacy → *Health*, payroll → *Salary*, ….
3. Not sure (unknown merchant, transfer to a person, bare "account debited")
   → saved without category, user is asked: a notification
   ("What was ETB 250?"), a home card and the **What was this?** screen.
   One tap categorizes it and every other pending transaction from the same
   merchant, and remembers it for the future.

## Code map

| Where | What |
|---|---|
| `shared/data/sms/.../parser/` | One parser per provider + fixtures/tests |
| `shared/data/sms/.../SmsImporter.kt` | The whole pipeline |
| `shared/data/sms/.../Categorizer.kt` | Keyword rules |
| `shared/data/sms/.../receive/` | Broadcast receiver + worker |
| `feature/sms-finance/` | `SmsSetupScreen`, `CategorizeScreen` |
| `shared/data/core/.../db/sms/` | Room tables (dedup records, learned rules, provider→account) |

## Tests

| Test | What it proves |
|---|---|
| parser tests, `SmsDateTest` | each real SMS template, dates keep the time of day |
| `CategorizerTest`, `SmsImporterTest` | keyword rules, pipeline with fakes |
| `SmsFuzzTest` | 15k mangled/random SMS: no crash, no unsafe amount, no future date |
| `app/.../sms/SmsCorpusParseTest` | 6-month generated inbox (`SmsCorpus.kt`) parses exactly |
| `app/.../sms/SmsEndToEndTest` | Robolectric + real Hilt graph + real Room DB: setup wizard, balance after every SMS, net worth, categories, "What was this?", live SMS via the worker, duplicates, spam, re-running setup, skip path |
| `SmsScreensPaparazziTest` | screenshots of every setup step and the categorize screen |

Run: `./gradlew :shared:data:sms:testDebugUnitTest :app:testDebugUnitTest --tests 'com.ivy.wallet.sms.*'`
(needs `ANDROID_HOME`; Robolectric downloads the android-all jar on first run).

Adding a bank: write a `FinancialSmsParser`, add it to `FinancialProvider`
and `SmsParserModule`, add fixtures + a test.
