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
- **Moves between your own accounts** (`OwnTransfers`): when the same
  amount leaves one account and arrives in a *different* one within 10
  minutes (the owner's rule), the two SMS become one Ivy **transfer**
  (`To telebirr`): not spending, not income, and never a cash withdrawal.
  The credit may match the debit's principal (the fee stays on the "from"
  side) or its total; either SMS may arrive first. Shop payments are never
  paired, and in/out of the same account is left alone. One notification
  replaces the two: `ETB 1,000.00 moved CBE → telebirr`, with **Not a
  transfer**, which splits it back into a debit and a credit to categorize.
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
- **Titles** (`SmsTitles`): the account tag already names the bank, so the
  title says what or who: `Alem Cinema Bole` (company names lose `PLC`,
  `S.C.`, `Share Company`; when a brand follows `PLC` it is used:
  `HAILE AND ALEM INTERNATIONAL PLC ALEM CINEMA BOLE` → `Alem Cinema Bole`),
  `To Etenesh Asefa` / `From CBE` (ALL CAPS and all-lower names are
  title-cased, mixed case kept), `Abebe Kebede (Dashen)` for M-PESA's
  "bank - person", `Airtime top-up`, the package name, `Data bundle`,
  `Cash withdrawal`, and `Payment` / `Money received` for a bare
  debit/credit. Learned rules still key on the raw name.
- **telebirr merchant payments**: any "paid ETB X for <whatever> from <id> -
  <merchant> on <date>" ("goods purchased", "Service Fee", …), not only
  "goods purchased" (a cinema payment worded "for Service Fee" used to be
  missed).
- **Unreadable bank SMS**: a message that seems to come from a supported
  bank (`ProviderParserRegistry.providerFor`) and moves money
  (`SmsImporter.looksLikeMoney`: an amount plus "debited/paid/received/…",
  not a code or promotion) but matches no known wording gives
  `Result.Unreadable`: a notification "Ivy couldn't read this telebirr SMS"
  showing the text, with a **Share** button so the wording can be added. Nothing
  is recorded; the next SMS that states the balance fixes the account.
- **Weekly summary** (`WeeklySummary`, `SmsWeeklyWorker`, channel "Weekly
  summary"): Sunday 19:00 (phone time), the last 7 days: spent, top 3
  categories, money in, bank fees & taxes, how many still need a category.
  Transfers and Ivy's corrections (opening balance, cash on hand, balance
  sync) are not spending. Scheduled (unique, KEEP) when setup turns tracking
  on and at every app start while it is on.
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
   pharmacy → *Health*, cinema/movie/Netflix → *Entertainment* (Ivy's
   default category name), payroll → *Salary*, ….
3. Not sure (unknown merchant, transfer to a person, bare "account debited")
   → saved without category, user is asked: a notification
   ("What was ETB 250?"), a home card and the **What was this?** screen.
   A tap on a category answers **that transaction only**. Under the note
   field, **Always use this for <who>** (ticked by default for shops, not for
   people, who get money for many things) also teaches the rule and applies
   it to the other waiting transactions from them ("and the 2 more waiting").
   **Skip** leaves just that one without a category.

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
