# Runs every test for both apps, with made-up data only, and prints one summary.
#   .\test-all.ps1              laptop tests, phone tests on the laptop, and phone tests on the emulator
#   .\test-all.ps1 -NoEmulator  skip the emulator part (the quickest full check)
#
# The on-device tests erase the app's data on the device they run on, so they only ever run on the
# Android emulator (mt_test), never on a real phone, even one plugged in.
param([switch] $NoEmulator)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$results = [ordered]@{}

function Step($name, [scriptblock] $work) {
    Write-Host "`n=== $name" -ForegroundColor Cyan
    $started = Get-Date
    try {
        & $work
        $results[$name] = "passed ({0:n0}s)" -f ((Get-Date) - $started).TotalSeconds
    } catch {
        Write-Host $_ -ForegroundColor Red
        $results[$name] = "FAILED: $_"
    }
}

# ---- laptop: core, shared contract, web API, and the page in a real browser
Step 'Laptop (SpendTest, ContractTest, ApiTest, WebTest, SecurityTest, ModelTest, InjectionTest, ShapeTest)' { .\build.ps1 -TestOnly }

# ---- phone: logic tests on the laptop's Java, including the shared contract
$env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
$gradle = Join-Path $PSScriptRoot 'android\gradlew.bat'
function Gradle {
    $ErrorActionPreference = 'Continue'
    Push-Location android
    try { & $gradle --console=plain -q @args 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match 'FAIL|error|e: ' } | Write-Host }
    finally { Pop-Location }
    if ($LASTEXITCODE) { throw "gradle $args failed" }
}
function Report($folder) {
    foreach ($file in Get-ChildItem $folder -Recurse -Filter *.xml -ErrorAction SilentlyContinue) {
        $x = [xml](Get-Content $file.FullName)
        foreach ($s in $x.SelectNodes('//testsuite')) { Write-Host ("  {0}: {1} tests, {2} failed" -f $s.name, $s.tests, ([int]$s.failures + [int]$s.errors)) }
        foreach ($c in $x.SelectNodes('//testcase[failure or error]')) { Write-Host "  FAIL $($c.classname).$($c.name)" -ForegroundColor Red }
    }
}
Step 'Phone logic (unit tests)' {
    Remove-Item android\app\build\test-results\testDebugUnitTest -Recurse -Force -ErrorAction SilentlyContinue
    try { Gradle testDebugUnitTest } finally { Report android\app\build\test-results\testDebugUnitTest }
}

# ---- phone: encrypted database, PIN lock and screens, on the emulator
if (-not $NoEmulator) {
    Step 'Phone on emulator (device tests)' {
        $sdk = "$env:LOCALAPPDATA\Android\Sdk"
        $adb = "$sdk\platform-tools\adb.exe"
        $serial = (& $adb devices) -match '^emulator-\d+\s+device' | ForEach-Object { ($_ -split '\s+')[0] } | Select-Object -First 1
        if (-not $serial) {
            Write-Host 'Starting the mt_test emulator (no window)...'
            Start-Process "$sdk\emulator\emulator.exe" -ArgumentList '-avd', 'mt_test', '-no-window', '-no-audio', '-no-boot-anim', '-no-snapshot-save' -WindowStyle Hidden
            $deadline = (Get-Date).AddMinutes(4)
            do {
                Start-Sleep 5
                $serial = (& $adb devices) -match '^emulator-\d+\s+device' | ForEach-Object { ($_ -split '\s+')[0] } | Select-Object -First 1
            } until (($serial -and (& $adb -s $serial shell getprop sys.boot_completed 2>$null) -match '1') -or (Get-Date) -gt $deadline)
            if (-not $serial) { throw 'The emulator did not start. Run with -NoEmulator to skip this part.' }
        }
        $env:ANDROID_SERIAL = $serial # never a real phone
        Remove-Item android\app\build\outputs\androidTest-results -Recurse -Force -ErrorAction SilentlyContinue
        try { Gradle connectedDebugAndroidTest } finally { Report android\app\build\outputs\androidTest-results }
    }
}

Write-Host "`n=== Summary" -ForegroundColor Cyan
$results.GetEnumerator() | ForEach-Object { Write-Host ("{0,-52} {1}" -f $_.Key, $_.Value) -ForegroundColor $(if ($_.Value -like 'passed*') { 'Green' } else { 'Red' }) }
if ($results.Values | Where-Object { $_ -notlike 'passed*' }) { exit 1 }
