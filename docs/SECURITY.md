# Security

[← Back to README](../README.md)

Money tracker is built for one person, on their own computer and phone. This page says what it
protects, how, and what it does **not** protect, so you can decide whether it is safe enough for you.

## Principles

1. **Read-only.** There is no code that can log in to a bank, pay, transfer or move money. Data comes
   in only through files you choose (statements, bills, screenshots). The optional assistant can change
   budgets but nothing else.
2. **Local only.** No account, no cloud and no server of ours. The dashboard answers only your own
   computer. Questions go only to a model on your own computer.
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

### What is not protected on the laptop

- **`data\spend.db` is not encrypted.** Anyone who can sign in to your Windows account, or who gets
  your disk, can read it. Use Windows sign-in with a strong password, and turn on BitLocker device
  encryption if your edition of Windows has it.
- **Names inside payment descriptions are kept** (for example a person you paid). They are your data,
  but keep it in mind before sharing the database.
- Other programs running as you can read the `data` folder.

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
