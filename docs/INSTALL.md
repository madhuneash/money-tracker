# Installing

[← Back to README](../README.md)

The laptop app is the main part. The phone app and the local language model are optional and can be
added later.

## What you need

| Software | Needed for | Where to get it |
|---|---|---|
| **Windows 10 or 11** | Everything. Bill photos and screenshots use the text reader built into Windows | — |
| **Java 25** (JDK) | Building and running the laptop app | Microsoft Build of OpenJDK 25: https://learn.microsoft.com/java/openjdk/download. Install it to the default folder, `C:\Program Files\Microsoft\jdk-25…`, which the scripts look for |
| **Git** | Downloading this project | https://git-scm.com |
| **PowerShell 5.1** | The build and start scripts | Already part of Windows |
| **Microsoft Edge** | Only the browser test in `build.ps1` | Already part of Windows |
| Android Studio | Only the phone app | https://developer.android.com/studio |
| An Android phone, Android 9 or later | Only the phone app | — |
| A local OpenAI-compatible model server | Only typed questions and the savings review | llama.cpp, vLLM, Ollama or LM Studio. See [ASSISTANT.md](ASSISTANT.md) |

The scripts pick Java 25 even if an older Java comes first on your `PATH`. Running plain
`java -jar spend.jar` with an older Java fails with `UnsupportedClassVersionError`.

## Step by step

### 1. Get the code

```powershell
git clone <this repository> money-tracker
cd money-tracker
```

### 2. Download the two libraries

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\get-libs.ps1
```

This puts Apache PDFBox 3.0.8 (reads statement PDFs) and sqlite-jdbc-3.54.1.0 (the database) into
`lib\`, straight from Maven Central. Each file is checked against its known SHA-1 fingerprint, and a
file that does not match is deleted. They are not stored in the repository.

### 3. Build and test

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

This compiles the app, runs every laptop test with made-up data, and creates `spend.jar`. It takes
about a minute. `.\build.ps1 -TestOnly` runs the tests without replacing `spend.jar`, so it works
while the app is open.

### 4. Start it

```powershell
powershell -ExecutionPolicy Bypass -File .\start.ps1
```

Open **http://localhost:8420**. The first start creates `data\spend.db`, your database. The `data`
folder is where everything personal lives, and git ignores it.

Stop the app with **Ctrl+C** in its window.

### 5. Optional: your own settings

```powershell
Copy-Item config\money-tracker.example.properties money-tracker.properties
notepad money-tracker.properties
```

You can change the port, the data folder, the language model and product lookups. See
[CONFIGURATION.md](CONFIGURATION.md).

### 6. Optional: language model for questions

Start any OpenAI-compatible server on this computer, then put its address and model name in
`money-tracker.properties`. See [ASSISTANT.md](ASSISTANT.md).

### 7. Optional: the phone app

See [PHONE-APP.md](PHONE-APP.md).

## Updating

```powershell
git pull
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

Your data in `data\` is kept, and the app updates the database layout by itself when it starts. To
be safe, copy the `data` folder somewhere private before updating.

## Problems

| Message | What to do |
|---|---|
| `Java 25 was not found in C:\Program Files\Microsoft` | Install the Microsoft Build of OpenJDK 25 to its default folder |
| `Missing lib/...jar` | Run `.\scripts\get-libs.ps1` |
| `did not match its expected SHA-1` | The download was damaged or changed. Try again later, and don't use the file |
| The page does not open | Check the app's window for errors and that nothing else uses port 8420 (change `port` in your settings) |
| Bill photos say Windows could not read text | Windows needs an OCR language pack: Settings → Time & language → Language, add English (United Kingdom) |
| `running scripts is disabled` | Start the scripts as shown, with `powershell -ExecutionPolicy Bypass -File` |
