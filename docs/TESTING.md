# Testing

[← Back to README](../README.md)

Every test uses **made-up data only**. Never add a real statement, bill or screenshot to the tests.

## Everything at once

```powershell
powershell -ExecutionPolicy Bypass -File .\test-all.ps1
```

This runs both apps' tests and prints a summary. It takes a few minutes. `-NoEmulator` skips the
on-device part, for the quickest full check.

## What is tested

| Suite | Where | Checks |
|---|---|---|
| **SpendTest** | `test/spend/SpendTest.java` | Reading statements and CSVs, categories, transfers, bills and bill matching (including "Awaiting statement"), gift cards, budgets, savings, sync, assistant tools, phone link |
| **ApiTest** | `test/spend/ApiTest.java` | Every action the dashboard can send, including bad requests |
| **SecurityTest** | `test/spend/SecurityTest.java` | The personal agent's tool server: owner-only access from the token (anyone else refused), refused tools and arguments, prompt-injection strings, strict argument checks (dates, limits, types, unknown fields), rate limits, and an audit log that is complete, hash-chained and free of tokens, amounts and words |
| **InjectionTest** | `test/spend/InjectionTest.java` | Attacks through words: database commands typed into every box and every assistant tool, names with hidden characters, and a pretend cloud model that obeys whatever a payee's name tells it. Nothing extra comes back and nothing changes |
| **ShapeTest** | `test/spend/ShapeTest.java` | New kinds of statement. Ordinary ones the app works out alone, never taking one of two answers that both add up. The rest go to a pretend local model: it sees no name or number, wrong answers import nothing, each kind is asked about once, and a cloud model hears nothing. `spend.ShapeTest model` scores the real local model on them |
| **ModelTest** | `test/spend/ModelTest.java` | Models, against a pretend service that keeps all it is sent: statements never arrive, the key goes only in its header, payments can't be changed, and a bill that isn't proved waits for you |
| **WebTest** | `test/spend/WebTest.java` | The dashboard clicked through in Microsoft Edge without a window: every page, month arrows, theme, search, categories, budgets, CSV import, questions, phone-size layout, screen-reader labels, and no errors in the console |
| **LayoutTest** + phone **InvoiceTest** | `test/spend`, `android/app/src/test` | Statements from made-up banks the app has no reader for, altered ones and other documents being refused, and PDF bills (`test/fixtures/pdf-bills.txt`) read the same on both |
| **ContractTest** + phone **SharedFixtureTest** | `test/spend`, `android/app/src/test` | Both apps read `test/fixtures/shared.csv` to the same ids, amounts, masking and categories, so syncing never counts a payment twice |
| **Phone logic** | `android/app/src/test` | Statements, bills, keypad sums, filters, finding the laptop |
| **Phone on the emulator** | `android/app/src/androidTest` | The encrypted database (unreadable without its key), PIN lock, wrong-PIN pauses, key store fallbacks, sync merging, bill matching, and a walk through the screens from choosing a PIN to erasing everything |

## Laptop only

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1 -TestOnly
```

This doesn't replace `spend.jar`, so it works while the app is open.

## Assistant bridge

```powershell
python personal-agent/test_bridge.py
```

Runs `money_tracker_bridge.py` against a stand-in Money tracker on 127.0.0.1, with made-up values: it
finds this computer by itself outside WSL, sends the token, refuses a `MONEY_TRACKER_URL` that is not
local, and offers no tools when the assistant's config names a cloud model. Use `python3` on macOS
and Linux.

## Phone tests

```powershell
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
cd android
.\gradlew.bat testDebugUnitTest
```

### On-device tests: emulator only

The on-device tests **erase the app's data** on the device they run on. `test-all.ps1` runs them only on
an Android emulator called **`mt_test`**, and never on a plugged-in phone. Create it once in Android
Studio (Device Manager → Create device, any recent Pixel and system image, name `mt_test`). The script
starts it without a window when it needs it.

Don't run `connectedDebugAndroidTest` yourself while your own phone is plugged in.

## Trying the dashboard with no real data

```powershell
java -Dport=8421 -Ddata=build/demo/spend.db -Dlookup=off -jar spend.jar
```

This opens an empty database in `build\demo` on http://localhost:8421. Import the made-up
`test/fixtures/shared.csv` to see it working.

## Scores, not just passes

How *often* bills are read right and questions answered right is measured separately: see [EVALS.md](EVALS.md).

## Adding a test

- Laptop: add checks to the matching suite with `eq(expected, actual, "what it checks")` (see
  `TestKit.java`). Each suite is a plain Java program, with no test framework.
- Phone: JUnit tests in `android/app/src/test`, and device tests in `android/app/src/androidTest`.
- Invent every value. For statements, start from `test/fixtures/shared.csv`.

## Pictures for the docs

The pictures in `docs/images` (shown in the [tour](SCREENSHOTS.md) and the README) are made from
invented data, never from a real database:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\screenshots.ps1
```

- **Dashboard:** `test/spend/Screenshots.java` fills a throwaway database with six months of an invented
  household, opens it in Microsoft Edge without a window, and saves a picture of each page.
- **Phone:** `DocsPicturesTest` runs on the `mt_test` emulator (start it first). It is skipped unless
  the instrumentation argument `pictures=true` is given, so normal test runs leave it out. Like the other
  device tests, it erases the app's data, so it never runs on a real phone. The app blocks screenshots
  (`FLAG_SECURE`), so the test captures its own screen from inside the app.

Add `-NoPhone` to retake only the dashboard pictures. Change the invented data in those two files, not by
using a real database.
