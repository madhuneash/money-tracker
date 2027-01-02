# How your documents and data are handled

[← Back to README](../README.md)

In short: every document you give the app is **read and then thrown away**. Only the payments, items
and amounts taken from it are kept, on your own computer or phone.

## Each kind of document

| What you give it | Laptop | Phone | What is kept |
|---|---|---|---|
| **Statement PDF** | Uploaded from your browser to the app on this computer and read in memory with PDFBox. Never written to disk by the app | Read in memory with PdfBox-Android. Never saved | Date, description (masked), amount and account of each payment, plus the file name (masked) so you can see what was imported |
| **Bank CSV** | Read in memory | Read in memory | The same as for a statement |
| **Bill photo** | Written to a new temporary folder only while the Windows text reader runs (a few seconds), then deleted with the folder. The reader runs on this computer | Read in memory with ML Kit's on-device model. A photo from the camera app is written to the app's private cache, read, overwritten and deleted | Shop, date, total and the item lines (name, quantity, price). Not the photo |
| **Receipt PDF or pasted text** | Read in memory | — | The same as for a bill photo |
| **Gift card screenshot** | Like a bill photo: a temporary file while it is read, then deleted | — | Shop, value, date and order number that you confirm. **Card numbers and PINs are never stored** |
| **Amazon order history or a receipt CSV** | Read in memory | — | Date, shop, item, quantity and price |

Where you keep your own copies of statements is up to you. `data\statements\` is a handy folder for
them, and git ignores it. The app does not need the files after importing.

## Masking

Before anything is saved, every run of **6 or more digits** (spaces and dashes allowed in between) is
replaced by `[number]`. This covers card numbers, account numbers, references and phone numbers in
payment descriptions and file names. Names inside descriptions (such as a person you paid) are **not**
removed.

## Where your data lives

Running from source, the laptop paths below are inside the project folder. The installed Windows app
keeps them in `%LOCALAPPDATA%\Money tracker` instead.

| Data | Laptop | Phone |
|---|---|---|
| Payments, categories, budgets, bills, gift cards | `data\spend.db`, and `data\spend-in.db` for India (SQLite, **not encrypted**) | App-private SQLCipher databases, one per country (encrypted) |
| Previous save, for undoing a wrong import | `data\spend.db.bak` | — |
| Key for the local model, if it needs one | `data\llm-key.txt` | — |
| Phone link certificate and paired phones (token hashes only) | `data\` | The laptop's address, pinned certificate and token, encrypted |
| Assistant token, if you set it up | `data\personal-agent-token.txt` | — |
| Your cloud model key, if you add one | `data\`, encrypted with Windows DPAPI | Encrypted, outside the database, so not in backups or sync. The laptop and phone each have their own |
| Your settings | `money-tracker.properties` | Inside the encrypted database |

Everything in this table is ignored by git.

## What leaves your computer

| What | To where | When | How to stop it |
|---|---|---|---|
| An unfamiliar **grocery product name** (for example "BRKFST PUDS 4PK"), alone, one at a time | Open Food Facts (`world.openfoodfacts.org`) | Only if you set `lookup=on`; off by default, so nothing is sent | It is off unless you set `lookup=on` in `money-tracker.properties` |
| Unclear **bills**, **questions** with the payments they look up, and the hidden **outline** of a new kind of statement | Anthropic, OpenAI or Google, whichever you choose | Only if you add your own key and turn that use on ([below](#if-you-turn-on-a-cloud-model)) | Settings, Reading and answers: choose **On this computer**, or **Forget key** on the phone |
| Nothing else | — | — | — |

Otherwise questions go to the model server on **your own computer**. Only the question and your category names
are sent to it, never payments. A bill the app can't read by itself is shown to the same model.

### If you turn on a cloud model

- **Bills:** a picture of a bill the app could not finish, drawn again so that hidden details such as where the
  photo was taken are left out. What is printed on the bill, such as your name or address, can be seen in it.
- **Questions:** your question (on the phone, also the last few in that conversation), then whatever the model looks up to answer it: dates, payees, amounts, accounts,
  bill items, budgets and trips. **Review this month** sends that month's totals.
- **Saved chats:** kept only on the phone, in the locked database and in a backup you make. Not in a laptop sync.
- **Speaking a question:** the phone's voice typing, usually Google's, hears it under its own terms. Only used when you tap
  the microphone.
- **New kinds of statement:** the outline of a statement the app could not make out, with every letter as x and every digit as 9. A few
  common words such as "balance", "date" and the months stay. No name, number, amount or date can be read from it.
- **Never:** a statement itself, passwords, or your data as a whole.

The service's own terms decide how long it keeps what it is sent, and it may charge you.

Between your phone and laptop, data travels only over your home network or Tailscale, encrypted with
TLS ([SECURITY.md](SECURITY.md#phone-link-laptop--phone)).

## Deleting your data

- **Laptop:** stop the app and delete the `data` folder (for the installed app, the whole `%LOCALAPPDATA%\Money tracker` folder). That removes everything.
- **Phone:** uninstall the app. The encryption key is destroyed with it, so nothing on the phone can be recovered.
  Backups you saved elsewhere stay there until you delete them.
- **One import:** see [Undoing a wrong import](USING.md#things-to-know).

## Statements you import

Statement files are read in memory and never copied, cached or kept. Only the transactions are stored:
date, description and amount, with long numbers in the description replaced by `[number]`. The name,
address, account number and balances printed on a statement are not stored.

A password-protected statement asks for its password, on the laptop page or on the phone. The password
opens that one file, in memory, and is then forgotten: it is never written to disk, logged or synced.
On the laptop it travels from the page to the app on your own computer only (`localhost`).

## Before sharing anything

- The `pdf-layout` and `describe` commands print a file's shape with letters and digits replaced. Still
  read their output before you share it.
- When reporting a bug, invent the details: copy a line, then change the shop, amounts and dates.
- Run `scripts\check-private-data.ps1` before pushing code ([CONTRIBUTING.md](../CONTRIBUTING.md)).
