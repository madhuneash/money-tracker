# Security

[← Back to README](../README.md)

Money tracker is built for one person, on their own computer and phone. This page says what it
protects, how, and what it does **not** protect, so you can decide whether it is safe enough for you.

## Principles

1. **Read-only.** There is no code that can log in to a bank, pay, transfer or move money. Data comes
   in only through files you choose (statements, bills, screenshots). The optional assistant can change
   budgets but nothing else.
2. **Local first.** No account and no server of ours. The dashboard answers only your own computer.
   Questions and unclear bills go to a model on your own computer. A cloud model is off until you add your
   own key and turn each use on ([Cloud model](#cloud-model-optional)). A statement itself never goes to any model.
3. **Keep as little as possible.** Statements, photos and screenshots are read and thrown away. Only
   the payments and items taken from them are kept ([DATA-HANDLING.md](DATA-HANDLING.md)).
4. **Few dependencies.** The laptop app uses two libraries (Apache PDFBox and sqlite-jdbc), downloaded
   from Maven Central and checked against fixed SHA-1 fingerprints. The dashboard loads nothing from
   the internet.

## Laptop app

| Protection | How |
|---|---|
| Only this computer can reach the dashboard | The server listens on `127.0.0.1` only |
| A web page elsewhere can't reach your data through DNS tricks | Requests whose `Host` is not `localhost` or `127.0.0.1` are refused |
| No outside scripts, framing or form posts | Content-Security-Policy: `default-src 'none'`, scripts and styles only from the page, pictures only built into the page, `connect-src 'self'`, `frame-ancestors 'none'`, `form-action 'none'`. Also `nosniff` and `no-referrer` |
| Stalled clients can't block the app | Request and response time limits |
| The language model stays local | Only model addresses on this computer are accepted. The model gets your question and category names, never your payments |
| Card and account numbers aren't stored | Long digit runs are masked on import |
| The data folder is yours alone | On first run the app's own `data` folder is restricted to your Windows account (SYSTEM, Administrators and other users removed). If you keep the database somewhere else with the `data` setting, only the app's own files there are restricted, and nothing else in that folder is touched |
| Keys and tokens are encrypted at rest | The cloud model keys, the personal-agent token and the password of the phone link's private key are wrapped with Windows DPAPI, tied to your account, so they cannot be used from a copy of the folder on another machine or account. (Moved to a new laptop, pair the phone again.) |
| Files made to cause trouble are refused | A PDF that unpacks to hundreds of megabytes, a date that does not exist, a year before 2000 or more than a month ahead in a CSV, and uploads over 5 MB are turned away with the reason. Payee names are kept to 300 characters |

### What is not protected on the laptop

- **`data\spend.db` is not encrypted.** The folder is locked to your Windows account, but the database
  file itself holds no extra lock, so anyone who can sign in to your account, or who gets your disk, can
  read it. Use Windows sign-in with a strong password, and turn on BitLocker device encryption if your
  edition of Windows has it. (The keys and token in the folder are separately encrypted, as above.)
- **Names inside payment descriptions are kept** (for example a person you paid). They are your data,
  but keep it in mind before sharing the database.
- **A program running as you can still read the folder.** The lockdown keeps out other accounts, not
  software running under your own sign-in; and DPAPI ties the keys to your account, not to this one app.
  Keep your account and devices trusted, and the folder out of cloud-synced locations.

## Phone link (laptop ↔ phone)

It runs while you start it (`.\start.ps1 phone-link` or **Phone link.cmd**), or always while you are
logged in to Windows once `.\scripts\phone-link-autostart.ps1` is set up (no window; `-Remove` takes it off).
The protections below are the same either way.

| Protection | How |
|---|---|
| Encrypted | TLS with a certificate made on your laptop |
| No fake laptop | The phone pins that certificate when pairing: you compare its fingerprint on both screens |
| No strange phones | Pairing needs an 8-digit code shown on the laptop, which expires. Each phone then gets its own secret token, and the laptop stores only its SHA-256 hash |
| Not reachable from the internet | Only home network addresses (10.x, 172.16–31.x, 192.168.x), Tailscale (100.64–127.x) and the laptop itself are answered |
| Least privilege | The phone can delete only payments created on the phone. Of gift cards, it can only name them, link or unlink payments made by gift card, and say that a payment is or is not one; purchases recorded on the laptop are undone there |

`java -jar spend.jar phone-link --forget` removes every paired phone. When Windows asks whether Java may
use the network, allow **private networks only**.

## Phone app

| Protection | How |
|---|---|
| Encrypted database | SQLCipher (AES-256) with a random key |
| Key protected by your PIN and the phone's hardware | The database key is wrapped with a key made from your PIN (PBKDF2-SHA256), and that is wrapped again with a hardware-backed Android Keystore key that never leaves the phone. A copy of the app's files can't be attacked on another computer |
| Fingerprint or face (optional) | A second copy of the key, wrapped by a Keystore key that only works after a strong biometric check. Enrolling a new fingerprint cancels it |
| PIN guessing | PIN of 6 to 12 digits. After 5 wrong PINs the app pauses for 30 seconds, doubling with each further wrong PIN, up to an hour. How many digits your PIN has is kept in the app's private storage, so it can open on the last one; the digits never are |
| Locks itself | After a minute in the background (5 minutes while you are in the camera or a file picker) |
| No screenshots or screen recording | `FLAG_SECURE` on every screen |
| No automatic backups | `allowBackup="false"` and no cloud or device-transfer backup |
| Backups you make are locked | One file, AES-256-GCM, with a key made from a password you choose (PBKDF2-SHA256, 600,000 rounds). It holds the data, the database key and the laptop pairing, but not your PIN. You pick where it goes in Android's own screen; the app never signs in to Google Drive |
| No statement or photo stored | Read in memory. A camera photo, which Android can only hand over as a file, is written to the app's private cache, read, then overwritten and deleted. Anything left by a crash is wiped at the next start |
| No tracking | ML Kit's usage reporting is removed from the app. The app has no analytics |

## Assistant tools (optional)

See [ASSISTANT.md](ASSISTANT.md#security). In short: off unless you create a token file. They listen
only on the private network between Windows and WSL, need that token, offer no tools at all if the
assistant is set up with a cloud model, and can change budgets but not bank data.

## Cloud model (optional)

Off by default. In **Settings, Reading and answers** you can use Anthropic, OpenAI or Google with your own key. The
laptop and the phone are set up apart, with the same rules.

| Protection | How |
|---|---|
| Statements stay with the app's own readers | A statement is never given to a model. Where the app cannot make a layout out, even after trying every way its dates, amounts and balances could be written, the model on this computer, or a cloud model if you allow it that, is shown a copy with every letter an x and every digit a 9 (a few common banking words stay), and can only fill in a form (`Shape`); the statement's own sums still decide what is imported. A bill's words are checked first (`StatementGuard`): sort codes, opening or closing balances, several account words, or rows of dated amounts keep it back, and so does a page with no readable words. A PDF that a statement reader recognises is kept back whatever it says. This is strict: an invoice laid out like a statement is kept back too, and you fill it in yourself |
| Everything is read-only | It reaches your money only through the app's MCP server: the `CLOUD` role in `AgentPolicy` on the laptop, `McpServer` inside the phone app. Both offer only tools that read. It cannot change a payment or a budget, or see a file. The app decides this, not the model |
| Hidden words can't change anything | There is no tool that changes anything, so words in a payee's name or on a bill have nothing to use |
| Only three addresses | They are fixed in the code, and redirects are not followed |
| Your key | Checked with the service, then kept in the git-ignored `data` folder, encrypted with Windows DPAPI and tied to your account. The page never shows it again, and it goes only in the request's header. **Forget key** deletes it here; also delete it at the service. On the phone it is locked with the data's own key and the phone's hardware, opens only while the app is unlocked, and is in no backup or sync |
| Audited | Each tool call is in the same log as the personal agent's, as role `cloud`. `data\model-use.jsonl` counts requests, time and tokens, never words or amounts. The phone keeps only this month's totals of those |

No rule can be perfect at telling a photo of a statement from a bill. If that matters to you, leave bills on
the local model.

## Your responsibilities

- Keep Windows and Android up to date, and use a screen lock on both.
- Keep the `data` folder out of cloud-synced folders (OneDrive, Dropbox) unless you accept that copy.
- Never commit the `data` folder or `money-tracker.properties`. `.gitignore` already leaves them out,
  and `scripts\check-private-data.ps1` checks before you push ([CONTRIBUTING.md](../CONTRIBUTING.md)).
- If you build the phone app for release, keep your signing key private and backed up.

## Reporting a security problem

Please don't open a public issue for a security problem. Use GitHub's **Report a vulnerability** button
(private security advisories) on this repository, with enough detail to reproduce it, and **no real
financial data**.
