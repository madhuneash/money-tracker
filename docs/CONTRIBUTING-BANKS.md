# Adding your bank

The app reads HSBC (credit card and current account), Monzo, HDFC and City Union Bank statement PDFs, and CSV downloads from
most banks, in the UK and in India. If your bank isn't covered, clone the repository and add it on your
own computer. Your statements never need to leave it.

## 1. Try a CSV first (no code)

Most banks let you download transactions as CSV, often called "delimited", "comma separated" or
"Excel (CSV)". Import it from **Import → Bank CSV**, in the country your bank is in (the switch at the
top of the page).

The reader finds the heading row by itself, even below the account details some banks print first, and
skips any summary under the last transaction. It knows these headings:

| Column | Headings it recognises |
|---|---|
| Date | Date, Transaction date, Txn date, Tran date, Value date |
| Description | Description, Name, Merchant, Details, Narration, Particulars, Transaction details, Remarks |
| Amount | Amount, Transaction amount (money out negative, or ending in Dr) |
| Money out | Money out, Paid out, Debit, Withdrawal amt., Withdrawal amount, Withdrawals, Dr |
| Money in | Money in, Paid in, Credit, Deposit amt., Deposit amount, Deposits, Cr |

Case, dots, brackets such as `(INR)`, and currency signs (£, ₹, Rs.) don't matter. Dates may have
two- or four-digit years: 01/11/26, 1-11-2026, 2026-11-01, 1 Nov 2026 and 01-Nov-26 all work.
Tab-separated files work too.

If your bank uses other headings, add them to `money-tracker.properties`, separated by commas. No code
change is needed:

```properties
csv.date=Posting Date
csv.description=Transaction Particulars
csv.out=Debit (INR)
csv.in=Credit (INR)
```

The phone app knows the same built-in headings. Headings from the settings file apply to the laptop
only, so import such a file there; it reaches the phone the next time they sync.

Files saved as real Excel workbooks (`.xls`, `.xlsx`) can't be read. Open them in a spreadsheet and
save them as CSV.

## 2. A statement PDF reader (code)

Most banks need no code: the laptop app works out a new layout by itself (`AnyStatement.java`) and proves it with the
printed balances. Write a reader only for a layout it refuses, or to use a bank's statements on the phone.

PDF statements have their totals printed on them, so the app can check every row it read and refuse a
statement that doesn't add up. That makes them the most reliable import, but each bank's layout needs
its own reader.

1. **See the layout without anyone's data.** This prints the statement's text with every letter
   replaced by x and every digit by 9, keeping only column headings and month names:

   ```powershell
   .\start.ps1 pdf-layout "C:\path\to\statement.pdf" layout.txt
   ```

   If the statement has a password, you are asked for it in the terminal. It isn't shown or saved.
   Read `layout.txt` before you share it with anyone.

2. **Write the reader.** Copy `src/spend/statements/MonzoStatement.java` (or `HdfcStatement.java` for a statement
   whose rows show one amount and a running balance) to a new class. Write `matches(text)` (a
   phrase only that bank prints, such as its web address) and `parse(text)` (which returns `Csv.Row`s,
   money out negative). Check the rows against the statement's printed totals or balances, and throw
   `IllegalArgumentException` with a clear reason when they don't agree.

3. **Register it** in `src/spend/statements/Statements.java`, before the HSBC credit card line (which is the
   fallback). Give the account name and the bank's country (`Country.UK` or `Country.INDIA`): the
   statement is then stored in that country's data, whichever country is showing.

4. **Check it on your real statement, privately.** This reads the PDF without importing it and prints
   every row (descriptions masked) with the totals, so you can compare them with the statement:

   ```powershell
   .\start.ps1 statement-check "C:\path\to\statement.pdf" check.txt
   ```

5. **Test it with invented data.** Add a statement text with the same layout but made-up shops,
   amounts, dates and numbers to `test/fixtures` (see `hdfc-statement.txt`), list it in
   `test/spend/ContractTest.java`, and run `ContractTest --write` to make its expected rows. Never commit
   a real statement or its real text.

6. **Do the same on the phone**, in `android/app/src/main/java/app/moneytracker/core/Statements.kt`,
   and check the same fixture in the phone's `SharedFixtureTest`.

7. Run `.\test-all.ps1 -NoEmulator` and `.\scripts\check-private-data.ps1` before committing.

## 3. Another country

Countries live in `src/spend/money/Country.java` and the phone's `core/Country.kt`: a code, a currency and
symbol, and the file their data is kept in. Each country's money is a separate database, so totals and
budgets never mix currencies. Built-in category rules for a country are in `Categories.java` and the
phone's `core/Categories.kt` (see the India rules for an example). Keep both apps' rules the same: the
shared test files in `test/fixtures` check that they read a statement identically.
