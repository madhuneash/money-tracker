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
| Phone link | `src/spend/PhoneLink.java` | Started by `.\start.ps1 phone-link`. Lets the phone sync and ask questions |
| Assistant tools | `src/spend/PersonalAgent.java`, `personal-agent/` | Optional MCP tools for an assistant running in WSL ([ASSISTANT.md](ASSISTANT.md)) |
| Tests | `test/spend/`, `android/app/src/test`, `android/app/src/androidTest` | See [TESTING.md](TESTING.md) |

## Main classes (laptop)

| Class | Job |
|---|---|
| `App` | Starts everything, serves the dashboard and its `/api/...` actions |
| `Store` | All reading and writing of payments, categories, gift cards, bills and sync. Its methods are synchronized |
| `Database` | Creates and upgrades the SQLite tables |
| `Settings` | Reads `money-tracker.properties` ([CONFIGURATION.md](CONFIGURATION.md)) |
| `Csv`, `HsbcCard`, `HsbcCurrent`, `MonzoStatement`, `PdfText` | Read bank CSVs and statement PDFs |
| `Categories` | Built-in keyword rules |
| `Transfers` | Finds money moved between your own accounts |
| `Bill`, `BillMatch`, `Screenshot`, `Receipts`, `Purchases` | Read bills and receipts, and match them to payments |
| `Extras` | Gift cards and grocery items |
| `Budgets` | Budgets over a range of months |
| `Query`, `Assistant`, `Advice` | Questions and the savings review with the local model |
| `ProductLookup` | Optional product name lookup on Open Food Facts |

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
   removed.

## Phone and laptop sync

The phone sends its payments, hand-set categories, rules, budgets, bill items and deletions. The laptop
merges them and replies with its own. Then:

- The same payment imported on both sides has the same id, so it is kept once.
- Hand-set categories: if both sides set one differently, the laptop's wins.
- Budgets: the most recently changed copy wins. A removed budget is kept as a marker, so the removal
  also syncs.
- The phone can delete only payments that were typed in or created on the phone.
- Where both sides have items for a payment, the laptop's are kept.

`ContractTest` (laptop) and `SharedFixtureTest` (phone) read the same made-up statement in
`test/fixtures` and must give the same ids, amounts, masking and categories. If they didn't, a sync
would count payments twice.

## Questions

The question and the list of your category names go to the local model, which replies with a filter
(categories, shops, dates, grouping). The app then runs that filter on your data. The model never sees
your payments, and it does no maths, so the figures can't be invented.

## Database

`data\spend.db` is SQLite. Amounts are whole **pence**, and money out is negative.

| Tables | Holds |
|---|---|
| `accounts`, `imports`, `transactions` | Accounts, imported files and every payment |
| `categories`, `category_rules`, `merchants`, `transfers` | Categories with their groups, your rules, payees and matched transfers |
| `budgets` | Budgets, with first and last month and whether they repeat |
| `bills`, `receipts`, `receipt_items`, `no_bill` | Bills and receipts with their items |
| `products`, `product_names`, `product_checks` | Product names and lookups |
| `gift_cards`, `gift_uses`, `gift_pending`, `gift_refs` | Gift cards and their use |
| `balances`, `goals` | Net worth and savings goals you type in |
| `reminders`, `done_once` | Reminders, and one-off upgrades already done |

The views `spend_lines`, `spend_by_category_month` and `spend_by_merchant_month` are there for your own
queries.

The phone's database has the same kind of tables, encrypted with SQLCipher.
