# How it works

[← Back to README](../README.md)

## The parts

```
 Your browser ──http://localhost:8420──▶ Laptop app (Java 25, spend.jar) ──▶ data\spend.db (SQLite)
                                           │        │
                     local model server ◀──┘        └──▶ Phone link (TLS, port 8443, only while you run it)
                     (questions, optional)                     ▲
                                                               │ home Wi-Fi or Tailscale
                                                        Phone app (Android) ──▶ encrypted database
```

| Part | Where | What it is |
|---|---|---|
| Laptop app | `src/spend/` | A small web server built on Java's own `HttpServer`, with no framework. It reads statements and bills, keeps the database and answers the dashboard |
| Dashboard | `web/index.html` | One HTML file with plain JavaScript and no outside scripts or fonts. It is built into `spend.jar` |
| Phone app | `android/` | Kotlin and Jetpack Compose, with an SQLCipher database. It works on its own |
| Phone link | `src/spend/phone/PhoneLink.java` | Started by `.\start.ps1 phone-link`. Lets the phone sync (payments, budgets, bill items, gift cards) |
| Assistant tools | `src/spend/assistant/PersonalAgent.java`, `personal-agent/` | Optional MCP tools for an assistant running in WSL ([ASSISTANT.md](ASSISTANT.md)) |
| Tests | `test/spend/`, `android/app/src/test`, `android/app/src/androidTest` | See [TESTING.md](TESTING.md) |

## Folders

| Folder | What is in it |
|---|---|
| `src/spend/` | The laptop app (Java), one package per feature: see the map below |
| `web/` | The dashboard (`index.html`) and the Windows text reader for bill photos (`ocr.ps1`) |
| `android/` | The phone app (Kotlin): `core/` reading and rules, `data/` its database and imports, `ui/` screens, `security/` the key store |
| `test/spend/`, `test/fixtures/` | Laptop tests, and the made-up statements and bills both apps are checked against |
| `personal-agent/` | The optional assistant bridge for WSL ([ASSISTANT.md](ASSISTANT.md)) |
| `scripts/` | Occasional jobs: libraries, private data check, release, screenshots, phone link at login |
| `config/`, `packaging/` | The example settings file, and the installer's icon and Start menu entry |
| `docs/` | These guides |

Everyday commands stay at the top: `build.ps1`, `start.ps1`, `test-all.ps1` and `Phone link.cmd`.

## Where each feature lives

Each feature is a package on the laptop and has the same name on the phone where it exists there.

| Feature | Laptop (`src/spend/`) | Phone (`android/app/src/main/java/app/moneytracker/`) | Tests |
|---|---|---|---|
| Starting the app, dashboard actions, commands | `App.java`, `Json.java`, `Settings.java`; `web/index.html` | `MainActivity.kt`, `Session.kt`, `ui/MainScreen.kt` | `ApiTest`, `WebTest` |
| **Statements and CSVs**: reading PDFs and bank downloads | `statements/`: `Statements.java` (which bank is which), `PdfText.java` (text and passwords), `Csv.java`, one reader per bank (`HsbcCard`, `HsbcCurrent`, `MonzoStatement`, `HdfcStatement` and `HdfcYearlyStatement`, `CubStatement`), `Narration.java` (cleans Indian narrations), `Describe.java`, `BankCheck.java` | `core/Statements.kt`, `core/IndiaStatements.kt`, `core/Csv.kt`, `data/Importer.kt`, `ui/AccountsScreen.kt` | `SpendTest`, `ContractTest`, `SharedFixtureTest`, `CoreTest` |
| **Money**: payments, countries, categories, budgets, transfers, totals | `money/`: `Store.java` (all reading and writing), `Database.java` (tables), `Country.java`, `Categories.java`, `Budgets.java`, `Transfers.java`, `Extras.java` (gift cards, reminders), `Query.java` | `core/Ledger.kt` (totals, brought forward), `core/Categories.kt`, `core/Country.kt`, `core/Budget.kt`, `data/Repository.kt`, `ui/StatsScreen.kt`, `ui/TransactionsScreen.kt`, `ui/EditScreens.kt` | `SpendTest`, `OpeningViewTest`, `UiLogicTest` |
| **Bills and receipts**: photos, gift card screenshots, matching to payments | `bills/`: `Bill.java`, `BillMatch.java`, `Purchases.java`, `FoodTypes.java`, `Receipts.java`, `Screenshot.java`, `ProductLookup.java` | `core/Bills.kt`, `data/BillReader.kt`, `data/Capture.kt`, `ui/BillScreens.kt` | `SpendTest`, `BillsTest`, `ContractTest` (curled bill) |
| **Phone link**: pairing and sync | `phone/PhoneLink.java` | `ui/laptop/` (`LaptopLink.kt`, `LaptopFinder.kt`, `LaptopScreens.kt`) | `SpendTest`, `LaptopFinderTest` |
| **Assistant**: questions, savings review, MCP tools | `assistant/`: `Assistant.java` (local model), `Advice.java`, `PersonalAgent.java`; `personal-agent/` | None (the phone has no questions panel) | `SpendTest`, `personal-agent/test_bridge.py` |
| **Security** | TLS and tokens in `phone/PhoneLink.java`; `scripts/check-private-data.ps1` | `security/Vault.kt`, `ui/LockScreen.kt`, `ui/SettingsScreen.kt` | `SpendTest`, `DataOnDeviceTest` |

To add a bank, see [CONTRIBUTING-BANKS.md](CONTRIBUTING-BANKS.md).

## From statement to dashboard

1. **Reading.** A PDF's text is pulled out in memory with Apache PDFBox. The layout reader for that
   bank turns it into rows, and the rows must add up to the statement's printed totals. A CSV is read
   by its headings.
2. **Masking.** Runs of digits that look like card or account numbers are masked before anything is
   saved ([details](DATA-HANDLING.md#masking)).
3. **Identity.** Each payment gets an id made from its account, date, amount and description, plus a
   count for identical payments on the same day. Importing the same payments again, from an overlapping
   file or from the phone, adds nothing.
4. **Categorising.** Your own rules are checked first, and the longest matching keyword wins. Then the
   built-in rules are checked in order. Money in that matches nothing is Income, and money out is
   Uncategorised. A category you set by hand on a payment always stays.
5. **Transfers.** A payment out and a payment in on two of your accounts, with the same amount, within
   4 days and with transfer-like wording, are paired and left out of spending.
6. **Totals.** Spending is every payment out except transfers, gift card purchases, savings and money
   sent abroad. A gift card counts when it is used, not when it is bought.

## Bills

1. A photo is read with the Windows text reader (the laptop) or ML Kit (the phone). Both run on the
   device. Each price is lined up with its own name, even on a tilted or curled bill.
2. The bill's shop, date, total and lines are found, and the lines must add up to the total.
3. **Matching** to a bank payment, the same on both apps:
   - the same amount,
   - the bank payment dated from 1 day before to 4 days after the bill,
   - the shop's first word in the bank description,
   - not from the Awaiting statement, Gift card, Points or Cash accounts,
   - a payment that has no items yet wins. If two payments fit equally well, you choose.
4. **No payment yet:** the bill becomes a payment on the account **"Awaiting statement"**, so it is
   counted at once. After each statement import or sync, the waiting payment is swapped for the bank's
   payment: the items move across, a category you set by hand moves too, and the waiting payment is
   removed. The bill's own date is kept beside the payment when the bank's differs. Several waiting bills
   from one shop that add up exactly to one of its payments (same days, no items yet, and nothing else
   fitting) are swapped for it together.

## Phone and laptop sync

The phone sends its payments, hand-set categories, rules, budgets, bill items and deletions. The laptop
merges them and replies with its own. Then:

- The same payment imported on both sides has the same id, so it is kept once.
- Hand-set categories: if both sides set one differently, the laptop's wins.
- Trips, and each payment's place on one: the most recently changed copy wins, and a removed trip stays removed.
- Budgets: the most recently changed copy wins. A removed budget is kept as a marker, so the removal
  also syncs.
- The phone can delete only payments that were typed in or created on the phone.
- Where both sides have items for a payment, the laptop's are kept.
- Corrected dates: the newest correction of each payment wins. A bank's own payment keeps the bank's date.
- Refunds: each side finds them by the same rules (`Refunds`). Only what you chose by hand is sent, and the newest choice wins.
- Gift cards are kept by the laptop. The phone sends the names, links and corrections (a payment that is or is not a gift card, a bill paid, or not paid, by gift card) made on it since the last sync, in order; these replace earlier choices on the laptop; the laptop makes them (reporting any it cannot), then sends back every card with its purchases, and the payments with their new costs.

`ContractTest` (laptop) and `SharedFixtureTest` (phone) read the same made-up statement in
`test/fixtures` and must give the same ids, amounts, masking and categories. If they didn't, a sync
would count payments twice.

## Questions

The question and the list of your category names go to the local model, which replies with a filter
(categories, shops, dates, grouping). The app then runs that filter on your data. The model never sees
your payments, and it does no maths, so the figures can't be invented.

## Database

`data\spend.db` (UK) and `data\spend-in.db` (India) are SQLite. Amounts are whole **pence** or
**paise**, and money out is negative.

| Tables | Holds |
|---|---|
| `accounts`, `imports`, `transactions` | Accounts, imported files and every payment |
| `categories`, `category_rules`, `merchants`, `transfers` | Categories with their groups, your rules, payees and matched transfers |
| `budgets` | Budgets, with first and last month and whether they repeat |
| `bills`, `receipts`, `receipt_items`, `no_bill` | Bills and receipts with their items |
| `products`, `product_names`, `product_checks`, `product_types` | Product names, lookups and the food types you set |
| `gift_cards`, `gift_uses`, `gift_pending`, `gift_refs`, `gift_moved` | Gift cards and their use |
| `trips`, `trip_payments`, `foreign_amounts` | Trips, which payments you put on or took off them, and the foreign amount a statement printed |
| `balances`, `goals` | Net worth and savings goals you type in |
| `bill_orders`, `payment_dates` | When bills were ordered and which gift card payment belongs to each; dates you corrected |
| `openings` | Each account's balance before its earliest statement, where the statement prints it |
| `reminders`, `done_once` | Reminders, and one-off upgrades already done |

The views `spend_lines`, `spend_by_category_month` and `spend_by_merchant_month` are there for your own
queries.

The phone's database has the same kind of tables, encrypted with SQLCipher.
