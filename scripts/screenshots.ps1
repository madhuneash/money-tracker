# Retakes the pictures in docs\images from invented data:
#   laptop-*.png  the dashboard, in Microsoft Edge without a window (test\spend\Screenshots.java)
#   phone-*.png   the phone app on the mt_test emulator (DocsPicturesTest), never on a real phone
#   .\scripts\screenshots.ps1            both
#   .\scripts\screenshots.ps1 -NoPhone   the dashboard only
param([switch] $NoPhone)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)
$out = 'docs\images'
New-Item -ItemType Directory -Force $out | Out-Null

# ---- laptop
.\build.ps1 -TestOnly | Out-Null
$cp = 'build/classes;build/test;lib/pdfbox-app-3.0.8.jar;lib/sqlite-jdbc-3.54.1.0.jar'
$ErrorActionPreference = 'Continue'
& java --enable-native-access=ALL-UNNAMED -cp $cp spend.Screenshots $out 2>&1 | ForEach-Object { "$_" }
if ($LASTEXITCODE) { throw 'Taking the dashboard pictures failed' }
$ErrorActionPreference = 'Stop'
if ($NoPhone) { return }

# ---- phone, on the emulator only: the test erases the app's data where it runs
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$serial = (& $adb devices) -match '^emulator-\d+\s+device' | ForEach-Object { ($_ -split '\s+')[0] } | Select-Object -First 1
if (-not $serial) { throw 'Start the mt_test emulator first (test-all.ps1 shows how), or use -NoPhone.' }
$env:ANDROID_SERIAL = $serial
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
Push-Location android
try {
    $ErrorActionPreference = 'Continue'
    & .\gradlew.bat --console=plain -q installDebug installDebugAndroidTest 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match 'FAIL|error|e: ' }
    if ($LASTEXITCODE) { throw 'Installing on the emulator failed' }
} finally { Pop-Location; $ErrorActionPreference = 'Stop' }
$ErrorActionPreference = "Continue" # adb reports progress on stderr
$remote = '/sdcard/Android/data/app.moneytracker/files/docs-pictures'
& $adb -s $serial shell rm -rf $remote
& $adb -s $serial shell am instrument -w -e pictures true -e class app.moneytracker.DocsPicturesTest app.moneytracker.test/androidx.test.runner.AndroidJUnitRunner
foreach ($name in (& $adb -s $serial shell ls $remote)) {
    $name = $name.Trim()
    # Only the ones the docs show; the test also takes a few for checking by eye.
    if ($name -like 'phone-*.png' -and (Select-String -Quiet -SimpleMatch $name README.md, docs\SCREENSHOTS.md)) { & $adb -s $serial pull "$remote/$name" "$out\$name" 2>&1 | Out-Null; "  $name" }
}
& $adb -s $serial shell rm -rf $remote
