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
   - adds one `Opening balance` transaction per account so it shows the
     confirmed balance,
   - creates a `Cash` account with the cash amount (`Cash on hand`),
   - turns on live import.

**Past SMS are not imported as transactions.** They are only used to find the
accounts and their balances. Importing months of history without the full
context gave wrong totals (even negative money) and dozens of "What was
this?" questions about old spending. Tracking starts with the next SMS.

Skipped it? Home shows a "Set up from your bank SMS" card. Settings → Bank SMS
can re-run it any time (it's idempotent: the opening balance only corrects
the difference). Already ran an older version that imported history? Use
Settings → Delete all user data (or reinstall), then run setup again.

## Every new SMS

`SmsReceiver` → `SmsWorker` → `SmsImporter.import()`:

parse → validate amount → skip duplicates (`provider:reference`) →
account for that provider (auto-created, one per provider) → category →
save.

- Amount = what left the account, **including fees/VAT** (so balances match).
- If the SMS states the new balance, the account is synced to it
  (`Balance sync` transaction) so missed SMS can't make the net worth drift.
- "You received ETB 5 airtime" is phone credit, not money, so it's ignored.
- **ATM / cash withdrawals** become an Ivy **transfer** from the bank account
  to `Cash`: the bank loses amount + fee, Cash gains the amount. Not spending,
  no category question. Detected when the SMS says `ATM`, `withdrawal`,
  `withdrawn`, `cash out`, `አውጥተዋል` (not "ATM card" payments), or when it is
  a bare debit with a fee, nobody on the other side and a round amount
  (multiple of ETB 100). That is how CBE sends real ATM and branch
  withdrawals: `debited with ETB 4016.8 including Service charge
  ETB14.00ETB0.70 and VAT(15%) ETB2.10`. A wrong guess: **Not cash** on the
  notification makes it an expense to categorize; the other way round, the
  **Cash withdrawal** chip on "What was this?".
- **Fees inside the amount** ("including Service charge …"): the parser
  splits the stated amount into principal + service charge + DRRF (the second
  number, 5% of the charge; confirmed by the owner) + VAT
  (`SmsParseUtils.extractIncludedFees`, used by CBE and Dashen). Dashen has no
  real sample yet: the owner expects it to match CBE's wording
  (`SmsFixtures.Dashen.ASSUMED_ATM_WITHDRAWAL`); swap in a real SMS when one
  arrives.
- **Notes**: if the SMS carries one (`Reason: …`, `Remark: …`, `Narration: …`,
  `Comment: …`, `Purpose: …`) it becomes the transaction's description
  (shown under the title in Ivy's lists) and is also used to guess the
  category. The description also lists the fees: `fees ETB 14.70 · VAT ETB 2.10`.
- **Fees & taxes, tracked separately but counted once**: each transaction's
  amount includes its fees (so balances match the bank); the breakdown is
  stored beside it in `sms_import_records` (`fee`, `vat`, `drrf`,
  `totalAmount`). Settings → **Bank fees & taxes** (`SmsFeesScreen`,
  `SmsImporter.feesByMonth`) shows service charges, VAT, disaster recovery
  and other fees per month.
- **Every recorded transaction notifies** (`SmsNotifier`), with an
  **Add a note** reply (`SmsNotificationReceiver`, not exported):
  - sure: `−ETB 20.00 · Groceries` (quiet channel "Recorded from SMS"),
  - not sure: `What was ETB 30.00?` (tap → What was this?),
  - ATM: `ETB 4,016.80 moved to Cash`, plus a **Not cash** button.
  The typed note goes first in the description (replacing an earlier note,
  keeping the fee). If the transaction still needs a category and the note
  names one ("lunch", "taxi"), it is categorized from it, without teaching
  the merchant rule (one person gets paid for many things).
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
   merchant, and remembers it for the future. Each card has an optional note
   field.

## Code map

| Where | What |
|---|---|
| `shared/data/sms/.../parser/` | One parser per provider + fixtures/tests |
| `shared/data/sms/.../SmsImporter.kt` | The whole pipeline |
| `shared/data/sms/.../Categorizer.kt` | Keyword rules |
| `shared/data/sms/.../receive/` | Broadcast receiver + worker |
| `feature/sms-finance/` | `SmsSetupScreen`, `CategorizeScreen`, `SmsFeesScreen` |
| `shared/data/core/.../db/sms/` | Room tables (dedup records, learned rules, provider→account) |

## Tests

| Test | What it proves |
|---|---|
| parser tests, `SmsDateTest` | each real SMS template, dates keep the time of day |
| `CategorizerTest`, `SmsImporterTest` | keyword rules, pipeline with fakes |
| `SmsFuzzTest` | 15k mangled/random SMS: no crash, no unsafe amount, no future date |
| `app/.../sms/SmsCorpusParseTest` | 6-month generated inbox (`SmsCorpus.kt`) parses exactly |
| `app/.../sms/SmsEndToEndTest` | Robolectric + real Hilt graph + real Room DB: setup saves balances only; setup on 70% of the inbox, then the other 30% arrive live through the worker with the balance checked after each; categories, notifications, ATM → Cash, notes from the notification reply, "What was this?", missed SMS, duplicates, spam, re-running setup, skip path |
| `SmsScreensPaparazziTest` | screenshots of every setup step and the categorize screen |

Run: `./gradlew :shared:data:sms:testDebugUnitTest :app:testDebugUnitTest --tests 'com.ivy.wallet.sms.*'`
(needs `ANDROID_HOME`; Robolectric downloads the android-all jar on first run).

Adding a bank: write a `FinancialSmsParser`, add it to `FinancialProvider`
and `SmsParserModule`, add fixtures + a test.
