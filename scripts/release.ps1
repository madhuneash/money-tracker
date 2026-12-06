# Builds the files to attach to a GitHub release, into dist\:
#   MoneyTracker-<version>-setup.exe         Windows installer (needs the WiX Toolset, see docs/RELEASING.md)
#   MoneyTracker-<version>-windows.zip       the same app, unzip and run, no installer needed
#   MoneyTracker-<version>.apk               Android app
#   SHA256SUMS.txt                           fingerprints, so downloads can be checked
# The version is versionName in android\app\build.gradle.kts, so both apps share it.
#   .\scripts\release.ps1              everything
#   .\scripts\release.ps1 -NoPhone     Windows only
param([switch] $NoPhone)
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot -Parent)

$jdk = Get-ChildItem "$env:ProgramFiles\Microsoft" -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '^jdk-|-hotspot$') } | Select-Object -Last 1
if (-not $jdk) { throw 'Java 25 was not found in C:\Program Files\Microsoft.' }
$jpackage = "$($jdk.FullName)\bin\jpackage.exe"

$gradleFile = Get-Content android\app\build.gradle.kts -Raw
$version = [regex]::Match($gradleFile, 'versionName\s*=\s*"([0-9.]+)"').Groups[1].Value
if (-not $version) { throw 'versionName not found in android\app\build.gradle.kts' }
Write-Host "Version $version"

# ---- the laptop app: tested, then packaged with its own Java, so users need nothing else
.\build.ps1
if (Test-Path dist) { Remove-Item dist -Recurse -Force }
$stage = 'build\package'
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force "$stage\input\lib", dist | Out-Null
Copy-Item spend.jar "$stage\input"
Copy-Item lib\*.jar "$stage\input\lib"

$common = @(
    '--name', 'Money tracker', '--app-version', $version,
    '--vendor', 'Money tracker contributors', '--copyright', 'MIT License',
    '--description', 'Private, read-only spend tracker',
    '--input', "$stage\input", '--main-jar', 'spend.jar', '--main-class', 'spend.App',
    '--icon', 'packaging\money-tracker.ico',
    # Only the parts of Java the app uses, which keeps the download small.
    '--add-modules', 'java.base,java.desktop,java.logging,java.naming,java.net.http,java.prefs,java.sql,jdk.httpserver,jdk.localedata,jdk.charsets,jdk.unsupported,jdk.zipfs',
    '--jlink-options', '--strip-debug --no-header-files --no-man-pages',
    '--java-options', '--enable-native-access=ALL-UNNAMED',
    '--win-console',
    '--add-launcher', 'Money tracker phone link=packaging\phone-link.properties'
)

function Package($kind, [string[]] $extra) {
    $ErrorActionPreference = 'Continue'
    & $jpackage --type $kind --dest "$stage\out" @common @extra 2>&1 | ForEach-Object { Write-Host "$_" }
    if ($LASTEXITCODE) { throw "jpackage $kind failed" }
}

# Unzip-and-run copy
Package 'app-image' @()
# Windows' own tar writes a standard zip (Compress-Archive in PowerShell 5.1 writes backslashes).
& "$env:SystemRoot\System32\tar.exe" -a -c -f "dist\MoneyTracker-$version-windows.zip" -C "$stage\out" "Money tracker"
if ($LASTEXITCODE) { throw 'zip failed' }
Remove-Item "$stage\out\Money tracker" -Recurse -Force

# Installer, when the WiX Toolset is installed
$wix = (Get-Command candle.exe -ErrorAction SilentlyContinue) -or (Get-Command wix.exe -ErrorAction SilentlyContinue)
if ($wix) {
    Package 'exe' @(
        '--win-per-user-install',            # no administrator rights needed
        '--win-menu', '--win-menu-group', 'Money tracker', '--win-shortcut', '--win-shortcut-prompt',
        '--win-dir-chooser',
        '--win-upgrade-uuid', '8f98f40e-38a0-4ce8-b29f-9e216e3cf5fc' # keep: lets new versions replace old ones
    )
    Move-Item "$stage\out\Money tracker-$version.exe" "dist\MoneyTracker-$version-setup.exe"
} else {
    Write-Host 'WiX Toolset not found, so no installer was made (the zip works without one). See docs/RELEASING.md.' -ForegroundColor Yellow
}

# ---- the phone app
if (-not $NoPhone) {
    $env:JAVA_HOME = "$env:ProgramFiles\Android\Android Studio\jbr"
    Push-Location android
    try {
        $ErrorActionPreference = 'Continue'
        & .\gradlew.bat --console=plain -q assembleRelease 2>&1 | ForEach-Object { "$_" } | Where-Object { $_ -match 'FAIL|error|e: ' } | Write-Host
        if ($LASTEXITCODE) { throw 'Phone build failed' }
    } finally { Pop-Location; $ErrorActionPreference = 'Stop' }
    Copy-Item android\app\build\outputs\apk\release\app-release.apk "dist\MoneyTracker-$version.apk"
    if (-not (Test-Path "$env:USERPROFILE\.money-tracker-signing\release.p12")) {
        Write-Host 'The APK is signed with the debug key. For a public release, make your own key: docs/PHONE-APP.md#signing' -ForegroundColor Yellow
    }
}

# ---- fingerprints
Get-ChildItem dist -File | Where-Object Name -ne 'SHA256SUMS.txt' | ForEach-Object {
    '{0}  {1}' -f (Get-FileHash $_.FullName -Algorithm SHA256).Hash.ToLower(), $_.Name
} | Set-Content dist\SHA256SUMS.txt -Encoding ascii

Write-Host "`nReady in dist\:" -ForegroundColor Green
Get-ChildItem dist | ForEach-Object { Write-Host ("  {0,-40} {1,8:n1} MB" -f $_.Name, ($_.Length / 1MB)) }
