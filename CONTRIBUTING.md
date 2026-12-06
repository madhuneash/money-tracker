# Contributing and publishing safely

[← Back to README](README.md)

## Before every push: the private data check

This app handles bank data, so the repository must never contain any. Run:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\check-private-data.ps1
```

It looks at **exactly the files git would publish** (following `.gitignore`, even before `git init`)
and reports:

- **Files that should never be published:** databases, backups, PDFs, bank CSVs outside
  `test/fixtures`, pictures outside the app icon folders, keys, certificates, tokens, `.apk` files,
  `local.properties`, `money-tracker.properties`, and anything in `data/`.
- **Private data inside files:** email addresses, UK phone numbers, sort codes, IBANs, National
  Insurance numbers, UK postcodes, card numbers (those that pass the Luhn check), personal folder paths
  such as `C:\Users\yourname`, private keys and API tokens, and IP addresses.
- **Your own words:** your Windows user name and git name and email are checked automatically. Add
  anything else that identifies you (your name, address, employer, family names, account nicknames) to
  `data\private-words.txt`, one per line. That file is never published, and a match is reported by its
  line number, not by the word.

It exits with code 1 if it finds anything. Fix each finding, or, if it is a made-up value, add the
comment `private-check: ok` on that line.

You can run it automatically before each commit with a git hook:

```powershell
Set-Content .git\hooks\pre-commit "#!/bin/sh`npowershell.exe -NoProfile -ExecutionPolicy Bypass -File ./scripts/check-private-data.ps1" -Encoding ascii
```

### First publish

1. Run `scripts\check-private-data.ps1` and fix any findings.
2. `git init`, then `git add .` and `git status`, and read the list of files.
3. Run the check again, then commit and push.

**If private data was ever committed**, deleting it in a later commit is not enough, because it stays in
the history. Rewrite the history (for example with `git filter-repo`) before pushing. If it was already
pushed, also treat the data as public: change any password, token or key in it.

## Ground rules

1. **Read-only.** No code that can pay, transfer or log in to a bank.
2. **Local only.** No new network calls, analytics or cloud services. Any feature that must go online
   has to be optional, send the least possible, and be described in [docs/DATA-HANDLING.md](docs/DATA-HANDLING.md).
3. **Don't keep documents.** Read statements, photos and screenshots, keep only what is taken from them,
   and delete any temporary file straight away.
4. **Made-up test data only.**
5. **Both apps agree.** A change to reading, categories or matching goes into both apps, and
   `test-all.ps1` must pass.
6. **Few dependencies.** The laptop app uses only Java's standard library, PDFBox and sqlite-jdbc.
   Discuss before adding a library.

## Code style

- Java 25 for the laptop and Kotlin for the phone, with no frameworks.
- Small classes with plain names. Comments say *why*.
- Messages for the user are plain English, with no stack traces.
- Amounts are whole pence (`long`), and money out is negative.

## Making a change

1. Read [docs/HOW-IT-WORKS.md](docs/HOW-IT-WORKS.md) for where things are.
2. Make the change, with a test using invented data.
3. Run `.\test-all.ps1` (or at least `.\build.ps1 -TestOnly` for laptop-only changes).
4. Update the docs if behaviour changed.
5. Run `.\scripts\check-private-data.ps1`.
6. Open a pull request saying what changed and why.

## Editing files on Windows

Don't rewrite source files with PowerShell `Get-Content`/`Set-Content`: Windows PowerShell 5.1 can change
their encoding and break characters such as `£`. Use your editor, or Git Bash tools.
