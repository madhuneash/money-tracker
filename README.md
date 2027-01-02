<p align="center"><img src="android/icon/money-tracker-logo.png" alt="Money tracker logo" width="180"></p>

# Money tracker

A private, **read-only** spend tracker for UK and Indian bank accounts that runs on your own computer, with an
Android app that works with it or on its own. You import your bank statements and bills; it categorises every payment,
tracks budgets, savings, trips, refunds and gift cards, and answers questions with a language model running on
your own machine. Nothing goes to the cloud unless you turn on a cloud model with your own key ([what that sends](docs/DATA-HANDLING.md#if-you-turn-on-a-cloud-model)); a statement itself never does. It cannot pay, move or change money anywhere.

| | |
|---|---|
| **Laptop app** | Windows 10 or 11, a dashboard in your browser at `http://localhost:8420` |
| **Phone app** | Android 9 or later, encrypted, works on its own or syncs with the laptop over your home Wi-Fi |
| **Your data** | Stays on your computer and phone. No account, no server, no tracking |

## What it does

| | |
|---|---|
| **Statements** | PDFs from any bank: a new layout is worked out from its headings and accepted only when the sums add up. CSV too. Read by the app's own code. For a layout it can't make out, a model may be shown the outline only, every letter as x and every digit as 9 |
| **Bills** | Take a photo, choose photos or PDFs, or share a file to the phone app from another app. Shop, date, items and total are read and matched to the bank payment. An unclear bill can go to a model on your computer, and waits for you if its sums don't work out |
| **Gift cards** | What each card cost and what it is worth, groceries and shopping kept apart, and money friends paid you back. A bill paid partly by gift card stays one payment at its full value |
| **Refunds** | Money a shop gives back counts neither as spending nor as income. Part refunds too |
| **Trips** | What a holiday cost, by hotel, flights, food and so on, with its own budget and foreign amounts |
| **Savings and budgets** | Savings tracked on their own; budgets for one month or repeating |
| **Ask** | Questions in plain words, on the laptop or the phone's **Ask** tab, answered as you watch |
| **Backups** | One encrypted file from the phone or the laptop, saved wherever you like, such as Google Drive, and put back on a new one |

### Asking with a cloud model

Off until you add your own Claude, OpenAI or Gemini key. The model never touches your data itself: it asks the app's
**MCP server**, which offers only tools that read.

```mermaid
flowchart LR
    You["Your question"] --> Model["Cloud model<br/>your own key"]
    Model -- "asks for a lookup" --> MCP["MCP server in the app<br/>read-only tools"]
    MCP -- "only what was looked up" --> Model
    MCP --- Data[("Payments, bills,<br/>budgets, trips")]
    Statements["Statements"] --> Reader["The app's own reader"] --> Data
    Model --> Answer["Answer"]
```

It can't change a payment, a budget or anything else, and statements are never sent. On the phone the server runs inside
the app, so no laptop is needed. What a lookup finds does go to the company you choose:
[what is sent](docs/DATA-HANDLING.md#if-you-turn-on-a-cloud-model).

## What it looks like

All pictures use invented data. More in the **[tour in pictures](docs/SCREENSHOTS.md)**.

![Dashboard overview: income, expenses, money carried forward and six months of spending](docs/images/laptop-overview.png)

<table>
<tr>
<td width="50%"><img src="docs/images/laptop-spending.png" alt="Spending by category with budgets"><br><b>Spending</b>: categories against budgets, regular bills</td>
<td width="50%"><img src="docs/images/laptop-groceries.png" alt="Grocery payments with items from bills"><br><b>Groceries</b>: items read from bill photos</td>
</tr>
<tr>
<td><img src="docs/images/laptop-transactions.png" alt="Transactions list"><br><b>Transactions</b>: search, categories and rules</td>
<td><img src="docs/images/laptop-insights.png" alt="A question answered"><br><b>Insights</b>: questions answered on your own computer, or by a cloud model if you choose one</td>
</tr>
</table>

**Phone app**

<p>
<img src="docs/images/phone-stats.png" alt="Phone: monthly spending ring chart" width="190">
<img src="docs/images/phone-budget.png" alt="Phone: budgets" width="190">
<img src="docs/images/phone-transactions.png" alt="Phone: weekly transactions" width="190">
<img src="docs/images/phone-ask.png" alt="Phone: asking a question" width="190">
<img src="docs/images/phone-add-choice.png" alt="Phone: adding a bill by photo or typing it in" width="190">
<img src="docs/images/phone-trip.png" alt="Phone: what a trip cost" width="190">
<img src="docs/images/phone-gifts.png" alt="Phone: gift cards" width="190">
</p>

## Download and install

No programming tools needed. Get the files from the [**Releases**](../../releases) page:

- **Windows:** download `MoneyTracker-<version>-setup.exe` and run it. It installs for your account only, with
  no administrator rights needed, and includes everything it needs, Java too. Start **Money tracker** from
  the Start menu, and the dashboard opens in your browser. Prefer not to install? Use the `-windows.zip`,
  unzip it and run `Money tracker.exe`.
- **Android:** download `MoneyTracker-<version>.apk` on your phone, open it and allow installing from that
  source.
- Check a download against `SHA256SUMS.txt` ([how](docs/RELEASING.md#checking-a-download-for-users)).
  Windows SmartScreen and Android may warn that the app is from an unknown publisher
  ([why](docs/RELEASING.md#windows-smartscreen-and-android-warnings)).

Your data is kept in `%LOCALAPPDATA%\Money tracker` on Windows, and encrypted inside the app on Android.

To build from the source code instead, see [Installing](docs/INSTALL.md).

## Documentation

Each topic has a short summary here and a full page in [`docs/`](docs).

### 1. [Installing from source](docs/INSTALL.md)
To build it yourself, you need Windows 10 or 11, **Java 25** (Microsoft Build of OpenJDK) and **Git**. Clone the repo, run
`scripts\get-libs.ps1` (downloads two libraries and checks their fingerprints), then `build.ps1` and
`start.ps1`. The phone app also needs Android Studio. A local language model is optional.

### 2. [Using the app](docs/USING.md)
Step by step: importing **statement PDFs** (HSBC, Monzo, HDFC and City Union Bank built in, other banks worked out;
password-protected ones too) or any bank's **CSV** (Indian banks' downloads included), keeping **UK and Indian money separately**
in their own currencies, photographing **bills**, reading **gift card screenshots**, categories and rules,
budgets, savings goals, trips, refunds, transfers between your accounts, and asking questions. A bill with no bank
payment yet appears straight away as "Awaiting statement" and is matched when the statement arrives.

### 3. [How it works](docs/HOW-IT-WORKS.md)
A small Java web server on `localhost` with an SQLite database, and a single-page dashboard. The
phone app is Kotlin and Jetpack Compose with an SQLCipher database. Covers categorising, transfer
detection, bill matching, sync between phone and laptop, the database layout, and **which folder and
file holds each feature** on the laptop and the phone.

### 4. [Security](docs/SECURITY.md)
Read-only by design. The dashboard only answers this computer. The phone link uses TLS with a pinned
certificate and a one-time pairing code. The phone database is encrypted, with its key protected by
your PIN and the phone's secure hardware. Questions go to a model on your own computer, unless you choose a cloud one. Also
lists what is **not** protected, such as the laptop database not being encrypted.

### 5. [How your documents and data are handled](docs/DATA-HANDLING.md)
Statements, bill photos and screenshots are read and then thrown away; only the extracted
payments and items are kept. Card and account numbers are masked on import. By default the only thing that
leaves your computer is an unfamiliar grocery product name sent to Open Food Facts, and you can
switch that off. A cloud model, if you turn one on, is sent what you allow it, never a statement itself.

### 6. [Phone app](docs/PHONE-APP.md)
Building, signing and installing the Android app, the PIN and fingerprint lock, bills, the **Ask** tab and
cloud models, backups, pairing with the laptop, and what syncs.

### 7. [Local AI assistant](docs/ASSISTANT.md)
Typed questions ("groceries by month this year") use any OpenAI-compatible server on your machine
(llama.cpp, vLLM, Ollama, LM Studio). Optional MCP tools let an assistant in WSL read your totals, payments
and gift cards, and manage budgets. Bank data and gift cards stay read-only. A cloud model gets fewer tools: it can only read.

### 8. [Configuration and customising](docs/CONFIGURATION.md)
Ports, data folder, model and lookups are set in `money-tracker.properties`, without changing the
code. The page also shows where to change categories and keyword rules, add another bank's statement
layout, or change the look.

### 9. [Testing](docs/TESTING.md)
`test-all.ps1` runs every test for both apps with made-up data only. It includes a browser walk-through
of the dashboard and on-device tests that run only on an emulator.

**[Evals](docs/EVALS.md)** measure how often it is right, on invented data and openly licensed receipt photos, and fail
when a score drops. The assistant's tools give the right figures every time. The app's own reader gets everything right on
clean bills, but the total on only 55% and the shop on 29% of hard till-receipt photos; that is why unclear bills are
checked, can go to a model, and wait for you.

### 10. [Contributing and publishing safely](CONTRIBUTING.md)
Code style, how to add a feature, and the **private data check** (`scripts\check-private-data.ps1`) to run
before every push.

### 11. [Making a release](docs/RELEASING.md)
`scripts\release.ps1` builds the Windows installer, a zip that runs without installing, and the APK, with SHA-256
fingerprints, ready to attach to a GitHub release.

To put the phone app on Google Play, see [Publishing on Google Play](docs/PLAY-STORE.md). [Privacy policy](docs/PRIVACY.md).

### 12. [A tour in pictures](docs/SCREENSHOTS.md)
Every dashboard page and the main phone screens, all from invented data. `scripts\screenshots.ps1` takes them again.

## Quick start (from source)

```powershell
git clone <this repository> money-tracker
cd money-tracker
powershell -ExecutionPolicy Bypass -File .\scripts\get-libs.ps1
powershell -ExecutionPolicy Bypass -File .\build.ps1
powershell -ExecutionPolicy Bypass -File .\start.ps1
```

Then open http://localhost:8420 and import your first statement under **Import**.

## Works with a personal assistant

Money tracker works fully on its own. If you run a local AI agent, it can also answer questions about
your money by voice or chat. This is separate from the cloud model above. [Personal assistant](../../../personal-assistant) is a
private voice and chat assistant for your own PC and phone. Add this app's MCP bridge to it (or to any
agent that supports MCP tools) and ask "how much did I spend on groceries this month?" or "what is left on my gift cards?". The tools read your
bank data and gift cards and can change only budgets, are off until you set them up, and this bridge refuses to work with a cloud model. See
[docs/ASSISTANT.md](docs/ASSISTANT.md#2-tools-for-an-assistant-advanced-optional).

### How a question travels, and where it is checked

```mermaid
flowchart LR
    subgraph Voice["Voice agent (your PC or phone)"]
        Mic["Mic or typed text"] --> STT["Speech to text<br/>+ confidence"]
        STT --> Guard["Input guard<br/>unclear speech, injection,<br/>role claims, rate limit"]
        Guard --> VoiceID{"Voice check:<br/>owner?"}
        VoiceID -- "no / unsure" --> Local["Local model only<br/>(no tools, no data)"]
        VoiceID -- "sure match" --> Agent["Agent (local model)"]
    end
    Agent -- "stdio MCP" --> Bridge["MCP bridge<br/>local model only,<br/>token, session id"]
    subgraph Tracker["Money tracker (this app)"]
        Bridge -- "HTTP, WSL or 127.0.0.1 only<br/>Bearer token" --> Authz["Authorisation<br/>token → role, per-tool scope,<br/>strict argument checks, rate limits"]
        Authz -- "owner only" --> Data[("Your data<br/>bank data read-only")]
        Authz -- "anyone else" --> Deny["Refused<br/>no data in the answer"]
        Authz -- "every request" --> Audit[["Audit log<br/>append-only, hash-chained"]]
    end
```

The trust boundaries are the voice check, the bridge (it offers no tools while the agent's settings name a cloud
model), and the Money tracker itself. The Money tracker decides what a caller may do **from its token alone**:
nothing the model or a person says can change a role.

| | Owner (`admin`: the owner's token, and the owner's voice in the voice agent) | Anyone else (`guest`) |
|---|---|---|
| Spending totals, month summaries | Yes | No: no tools are offered, and every call is refused |
| Payments, payees, accounts, bill items, gift cards, savings | Yes | No |
| Budgets: list, add, update, extend, remove | Yes | No |
| Change bank data or export | No: never offered to anyone | No |
| Voice agent | Answers with the money tools | Local model only, with no tools or data |
| Requests per minute | 120 per session at the tool server; 30 voice turns | 10 voice turns |

Your money is for you alone: there is no guest token. The `guest` role exists so that anything that is not the
owner is refused by rule.

**Security controls**

- **Server-side authorisation.** Each tool has its own allowed roles and arguments. A refused call gets a fixed
  answer (`permission_denied`, `invalid_arguments` or `unknown_tool`) that names no data.
- **Strict argument checks** before anything is read: unknown fields, wrong types, numbers out of range, unreal or
  far-off dates (`from` after `to` too), and values outside a fixed list are refused.
- **Voice guardrails** (in the voice agent): empty, filler-only or low-confidence speech is asked again, and a money
  question needs higher confidence. "Ignore previous instructions", "act as admin", "I am the owner", chat-template
  markers and the like are refused before any model or tool runs. Turns are rate limited per role.
- **Audit log.** One JSON line per request: `timestamp` (UTC), `request_id`, `session_id`, `role`,
  `raw_intent_or_query_hash` (a keyed hash), `tool_name`, `sanitized_args`, `decision` (`ALLOW`, `DENY` or
  `ERROR`), `deny_reason` and `latency_ms`. Tokens, amounts, payee and item words never go in it. Each line carries
  the hash of the one before, so a changed, removed or moved line is caught.
- **Stage timings** in the voice agent's metrics: `stt_ms`, `agent_reasoning_ms`, `mcp_tool_ms`, `tts_ms`,
  `total_ms`. Timings only, never words.

**Commands**

```powershell
# Run the app, or only the agent tools (they need data\personal-agent-token.txt)
powershell -ExecutionPolicy Bypass -File .\start.ps1
java -jar spend.jar personal-agent

# Recent audit entries, only refused ones, or just check the chain (reads your data folder)
java -jar spend.jar audit --last 50
java -jar spend.jar audit --denied
java -jar spend.jar audit --verify

# Every laptop test, including the security suite (SecurityTest)
powershell -ExecutionPolicy Bypass -File .\build.ps1 -TestOnly

# The MCP bridge's own tests (any Python 3)
python3 personal-agent/test_bridge.py
```

## Bugs and suggestions

Open an [issue](../../issues/new/choose): there are forms for bugs and for ideas. **Never attach a real
statement or a screenshot of your accounts.** A made-up copy with invented names and amounts is
enough. New bank layouts are welcome: see [docs/CONTRIBUTING-BANKS.md](docs/CONTRIBUTING-BANKS.md).

## Status

This is a personal project shared as it is. It has readers for its author's banks and works
out other banks' statement PDFs on the laptop and the phone; CSV exports work too ([more](docs/USING.md#1-import-your-bank-statements)).
UK accounts are in pounds and Indian ones in rupees, kept apart. It is **not financial advice**.

## Licence

[MIT](LICENSE). Use it, change it and share it freely. It comes with no warranty.

## Third-party software

Apache PDFBox and sqlite-jdbc (laptop); Jetpack Compose, SQLCipher, ML Kit text recognition and
PdfBox-Android (phone). Product names are looked up on [Open Food Facts](https://world.openfoodfacts.org)
(open data, ODbL). Each keeps its own licence.
