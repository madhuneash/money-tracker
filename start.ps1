# Starts the Money tracker with Java 25, whichever Java comes first on the PATH.
# Extra words are passed on, e.g.:  .\start.ps1 phone-link   or   .\start.ps1 personal-agent
$ErrorActionPreference = 'Stop'
$jdk = Get-ChildItem "$env:ProgramFiles\Microsoft" -Directory -Filter 'jdk-25*' -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.Name -replace '^jdk-|-hotspot$') } | Select-Object -Last 1
if (-not $jdk) { throw 'Java 25 was not found in C:\Program Files\Microsoft. Install it, then try again.' }
Set-Location $PSScriptRoot
& "$($jdk.FullName)\bin\java.exe" -jar spend.jar @args
