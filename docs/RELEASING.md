# Making a release (Windows app and APK)

[← Back to README](../README.md)

People who just want to use Money tracker shouldn't need Java, Git or Android Studio. A release on
GitHub gives them ready-made files:

| File | For | What the user does |
|---|---|---|
| `MoneyTracker-<version>-setup.exe` | Windows | Runs it. It installs for their own Windows account (no administrator rights) with Start menu entries and an optional desktop shortcut |
| `MoneyTracker-<version>-windows.zip` | Windows, without installing | Unzips it anywhere and runs `Money tracker.exe` |
| `MoneyTracker-<version>.apk` | Android 9 or later | Opens it on the phone and allows installing from that source |
| `SHA256SUMS.txt` | Checking downloads | Compares the file's fingerprint (see below) |

The Windows app includes its own trimmed copy of Java, so users don't need to install Java.

## How the installed Windows app behaves

- **Start menu → Money tracker:** starts the app and opens the dashboard in the browser. A console
  window shows that it is running. Close it to stop the app. Starting it again while it is running just
  opens the dashboard.
- **Start menu → Money tracker phone link:** starts the [phone link](PHONE-APP.md#syncing-with-the-laptop).
- **Data and settings** are kept in `%LOCALAPPDATA%\Money tracker` (the database in `data\`, settings in
  `money-tracker.properties`), not in the program folder. Uninstalling the app leaves them there. Delete
  that folder to remove your data.
- Updates: installing a newer `setup.exe` replaces the old version and keeps the data.

## Building the files

You need what [INSTALL.md](INSTALL.md) lists, plus Android Studio for the APK, plus, for the installer:

- **WiX Toolset 3.14**, which `jpackage` uses to make the `.exe` installer. Install it from
  https://github.com/wixtoolset/wix3/releases or with:

```powershell
winget install --id WiXToolset.WiXToolset
```

  Then open a new terminal so `candle.exe` is on the `PATH`. Without WiX, the script still makes the zip
  and the APK.

Then:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\release.ps1
```

It runs the laptop tests, then builds the files into `dist\`. Use `-NoPhone` to skip the APK. The version
comes from `versionName` in `android\app\build.gradle.kts`, so raise it there, along with `versionCode`, for
each release. `dist\` is ignored by git: release files go to GitHub Releases, not into the repository.

### Sign the APK with your own key

Android only installs an update over an app signed with the same key. For a public release, make your
own release key once ([PHONE-APP.md](PHONE-APP.md#signing)) and keep it safe. Otherwise the APK is signed
with your computer's debug key, and users would have to uninstall (and lose their phone data) whenever
the key changes.

## Publishing on GitHub

1. Run `.\test-all.ps1` and `.\scripts\check-private-data.ps1`.
2. Commit and push, then tag the version: `git tag v1.6` and `git push --tags`.
3. On GitHub: **Releases → Draft a new release**, choose the tag, write what changed, and attach every
   file from `dist\`.

Or with the GitHub CLI:

```powershell
gh release create v1.6 dist\* --title "Money tracker 1.6" --notes "What changed..."
```

## Checking a download (for users)

```powershell
Get-FileHash .\MoneyTracker-1.6-setup.exe -Algorithm SHA256
```

The result must match the line for that file in `SHA256SUMS.txt` on the release page.

## Windows SmartScreen and Android warnings

The installer and the APK aren't signed by a company certificate, so:

- **Windows** may show "Windows protected your PC". Choose **More info → Run anyway** if you trust the
  download. Code signing with a certificate removes this, but certificates cost money.
- **Android** asks you to allow installing apps from your browser or file manager. Play Protect may
  offer to scan the app.

Explain both in the release notes, so users know what to expect.
