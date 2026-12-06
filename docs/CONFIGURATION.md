# Configuration and customising

[← Back to README](../README.md)

## Settings file

Copy the example and edit your copy:

```powershell
Copy-Item config\money-tracker.example.properties money-tracker.properties
notepad money-tracker.properties
```

`money-tracker.properties` sits next to `start.ps1`. With the installed Windows app, it goes in
`%LOCALAPPDATA%\Money tracker` instead, next to its `data` folder. It is yours, and git ignores it. Every line is
optional. The app reads it when it starts, so restart the app after a change.

| Setting | Default | What it does |
|---|---|---|
| `port` | `8420` | Dashboard port: `http://localhost:<port>` |
| `data` | `data/spend.db` | The database. Its folder also holds keys, tokens and the backup |
| `lookup` | `on` | `off` stops grocery product names being looked up on Open Food Facts, so nothing is sent online |
| `llm.url` | `http://127.0.0.1:8000` | Your local model server ([ASSISTANT.md](ASSISTANT.md)). Must be `127.0.0.1` or `localhost` |
| `llm.model` | `local-model` | Model name sent to that server |
| `llm.keyfile` | `data/llm-key.txt` | File holding the server's API key, if it needs one |
| `personal-agent.port` | `8431` | Port of the optional assistant tools |
| `personal-agent.listen` | `wsl` | Where those tools listen: `wsl` (the network between Windows and WSL) or `local` (this computer only, 127.0.0.1, on any operating system) |
| `open.browser` | `on` for the installed app, `off` from source | Open the dashboard in your browser when the app starts |

A `-D` option before `-jar` wins over the file, which is handy for a one-off:

```powershell
java -Dport=8500 -Ddata=build/demo/spend.db -Dlookup=off -jar spend.jar
```

To use a different settings file: `-Dsettings=C:\path\to\file.properties`.

The phone link uses port **8443**, and the phone app expects that port. Change both
`PhoneLink.PORT` (laptop) and the `8443` in `android/.../ui/laptop/` together if you need another.

## Customising without code

Most day-to-day changes are made in the dashboard and kept in your database:

- **Your own keyword rules:** tick **Also group similar payments** when you change a category.
- **New categories:** type a new name in any category box.
- **Category groups:** **Group categories** on the Spending page.
- **Budgets, goals, net worth:** on their pages.
- **Product names:** **Rename or merge** on the Groceries page.

## Customising in code

After a code change, run `.\build.ps1` (laptop) or rebuild the phone app. If you change something both
apps do, change both and run `.\test-all.ps1` ([TESTING.md](TESTING.md)).

### Categories and keyword rules

| | Laptop | Phone |
|---|---|---|
| Category list and built-in rules | `src/spend/Categories.java` | `android/app/src/main/java/app/moneytracker/core/Categories.kt` |

Each rule is a category and a list of words separated by `|`, matched at the start of a word and
ignoring capitals:

```java
rule("Groceries", "tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado");
```

- Rules are checked **in order**, so put specific ones ("amazon prime", "uber eats") before general
  ones ("amazon", "uber").
- `\\b` means "end of word", so `bp\\b` matches "BP" but not "BPX".
- **Keep both apps the same.** A payment imported on the phone and on the laptop must get the same
  category, or sync shows differences. `ContractTest` and the phone's `SharedFixtureTest` check this on
  `test/fixtures/shared.csv`. After a deliberate change, refresh the expected results:

```powershell
java -cp "build/classes;build/test;lib/sqlite-jdbc-3.54.1.0.jar;lib/pdfbox-app-3.0.8.jar" spend.ContractTest --write
```

  Then check the difference in `test/fixtures/shared-expected.txt`.

**Special categories** have extra behaviour and are named in a few places:

| Category | Behaviour | Where the name is used |
|---|---|---|
| `Transfer` | Not spending | `Categories.TRANSFER`, `Transfers.java` |
| `Gift cards` | Counted when the card is used, not bought | `Store.GIFT_CARDS`, `Extras.java`, gift card rule in `Categories` |
| `Sent to India` | Money sent abroad, shown apart from UK spending | `Store.SENT_TO_INDIA`, `Store.mergeIndiaNames`, `web/index.html`, phone `core/Categories.kt`, `core/Ledger.kt`, `ui/StatsScreen.kt` |
| `Savings` | Money put aside, taken off what is carried to next month | `Store`, phone `core/Ledger.kt` |

To use money sent abroad for another country, change the category name and the services in the rule
(`remitly|western union|...`) in both apps. Search the code for the old name to find every place. If
your database already has payments in the old category, rename it in the dashboard first.

**Gift card shops** are the `Gift cards` rule in `Categories`. PerksAtWork's special handling (full
price, points cards, purchase history screenshots) is in `Store.java` (`isPerks`) and `Extras.java`.

### Adding another bank's statement PDF

1. Print the layout of one of your statements, with its letters and digits replaced:

```powershell
.\start.ps1 pdf-layout "C:\path\to\statement.pdf"
```

2. Copy `src/spend/MonzoStatement.java` to a new class. Write `matches(text)` (a phrase only that bank
   prints) and `parse(text)` (which returns `Csv.Row`s). Check the rows against the statement's printed
   totals, and refuse the statement if they don't add up.
3. Add it to the `/api/statement` handler in `App.java`, before the others.
4. Add a test with an **invented** statement text in `test/spend/SpendTest.java`.
5. For the phone, add the same reader to `core/Statements.kt`.

If you share a layout for others, share only the `pdf-layout` output, after reading it yourself.

### Bank CSV columns

`src/spend/Csv.java` finds columns by their headings (`column(h, "date", "transaction date")` and so
on). Add your bank's heading words there, and the same in the phone's `core/Csv.kt`.

### Bill matching

| Rule | Laptop | Phone |
|---|---|---|
| Days before and after a bill that a payment may be dated | `BillMatch.java`, `Store.resolveAwaiting` | `core/Bills.kt`, `data/Repository.kt` (`resolveAwaiting`) |
| Bill text reading | `Bill.java`, `Screenshot.java`, `web/ocr.ps1` | `data/BillReader.kt`, `core/Bills.kt` |

Keep both apps' matching windows the same, or a bill could match on one side and not the other.

### Look and feel

| | Where |
|---|---|
| Dashboard colours (light and dark) | The `:root` CSS variables at the top of `web/index.html` |
| Dashboard pages and text | `web/index.html` (one file, plain JavaScript) |
| Dashboard logo | The `<img class="logo">` and `<link rel="icon">` in `web/index.html` (an embedded PNG) |
| Phone colours | `android/.../ui/Theme.kt` |
| Phone logo | [PHONE-APP.md](PHONE-APP.md#changing-the-app) |

### Currency

Amounts are stored as whole pence and shown with `£`. Using another currency means changing how
amounts are shown in `web/index.html` and the phone's `ui/` files, and the statement readers.
