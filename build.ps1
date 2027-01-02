# Builds spend.jar and runs the tests. Needs only a JDK (25 or later).
#   .\build.ps1            compile, run every laptop test, package spend.jar
#   .\build.ps1 -TestOnly  compile and test, leave spend.jar alone (handy while the app is open)
param([switch] $TestOnly)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot

# An older JDK may come first on PATH, so prefer an installed JDK 25.
$jdk = Get-ChildItem "$env:ProgramFiles\Microsoft" -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '^jdk-|-hotspot$') } | Select-Object -Last 1
if ($jdk) { $env:Path = "$($jdk.FullName)\bin;$env:Path" }

# Compiler notes go to stderr. With 'Stop' set, PowerShell would count them as failures whenever the
# output is captured, so tools run through this and are judged by their exit code instead.
function Run {
    param([scriptblock] $command)
    $ErrorActionPreference = 'Continue'
    & $command 2>&1 | ForEach-Object { Write-Host "$_" }
}

# Two builds at once would delete each other's files, so the second one waits.
$lock = New-Object System.Threading.Mutex($false, 'MoneyTrackerBuild')
try { [void]$lock.WaitOne() } catch [System.Threading.AbandonedMutexException] { }

if (Test-Path build) { Remove-Item build -Recurse -Force }

$pdfbox = 'lib/pdfbox-app-3.0.8.jar'
$sqlite = 'lib/sqlite-jdbc-3.54.1.0.jar'
if (-not (Test-Path $sqlite)) { throw "Missing $sqlite. Run scripts\get-libs.ps1 first." }
if (-not (Test-Path $pdfbox)) { throw "Missing $pdfbox. Run scripts\get-libs.ps1 first." }

Run { javac --release 25 -Xlint:all -Xlint:-classfile -encoding utf8 -cp $pdfbox -d build/classes (Get-ChildItem src/spend -Recurse -Filter *.java).FullName }
if ($LASTEXITCODE) { throw 'Compile failed' }
Run { javac --release 25 -encoding utf8 -cp "build/classes;$pdfbox" -d build/test (Get-ChildItem test/spend/*.java).FullName }
if ($LASTEXITCODE) { throw 'Test compile failed' }
Copy-Item web build/classes/web -Recurse

# Each suite is its own program; all of them run even if one fails, then the build stops.
$failed = @()
foreach ($suite in 'SpendTest', 'LayoutTest', 'ContractTest', 'ApiTest', 'WebTest', 'SecurityTest', 'ModelTest', 'InjectionTest', 'ShapeTest') {
    if (-not (Test-Path "test/spend/$suite.java")) { continue }
    Write-Host "== $suite"
    Run { java --enable-native-access=ALL-UNNAMED -cp "build/classes;build/test;$pdfbox;$sqlite" "spend.$suite" }
    if ($LASTEXITCODE) { $failed += $suite }
}
if ($failed) { throw "Tests failed: $($failed -join ', ')" }
if ($TestOnly) { Write-Host 'All laptop tests passed (spend.jar not rebuilt)'; return }

# spend.jar finds the library relative to its own folder.
Set-Content build/manifest.txt "Class-Path: $pdfbox $sqlite", "Enable-Native-Access: ALL-UNNAMED" -Encoding ascii
# Tasks started at login hold spend.jar open: the personal agent tools (personal-agent\autostart.ps1) and
# the phone link (scripts\phone-link-autostart.ps1). Each is paused while spend.jar is replaced.
$running = @()
foreach ($task in @{ name = 'Money tracker - personal agent tools'; command = 'personal-agent' },
                  @{ name = 'Money tracker - phone link'; command = 'phone-link' }) {
    if (-not (Get-ScheduledTask -TaskName $task.name -ErrorAction SilentlyContinue)) { continue }
    $running += $task
    Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
        Where-Object { $_.CommandLine -match ('spend\.jar"?\s+' + $task.command) } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force; Wait-Process -Id $_.ProcessId -Timeout 10 -ErrorAction SilentlyContinue }
}
# Let Windows release their ports too, or the restarted copies cannot listen and stop at once.
if ($running) { Start-Sleep -Seconds 2 }
Run { jar --create --file spend.jar --main-class spend.App --manifest build/manifest.txt -C build/classes . }
$packaged = -not $LASTEXITCODE
# A task still finishing its last run ignores a new start, so each is checked and started again if needed.
foreach ($task in $running) {
    for ($try = 0; $try -lt 5; $try++) {
        if ((Get-ScheduledTask -TaskName $task.name).State -ne 'Running') { Start-ScheduledTask -TaskName $task.name }
        Start-Sleep -Seconds 3
        if (Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
            Where-Object { $_.CommandLine -match ('spend\.jar"?\s+' + $task.command) }) { break }
        if ($try -eq 4) { Write-Warning "$($task.name) did not start again: run Start-ScheduledTask '$($task.name)'" }
    }
}
if (-not $packaged) { throw 'Packaging failed (is the Money tracker still open? Close it, or use -TestOnly)' }
Write-Host 'Built spend.jar'
