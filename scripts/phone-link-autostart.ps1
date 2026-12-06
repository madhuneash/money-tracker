# Starts the phone link by itself each time you log in to Windows, with no window, so the phone app
# syncs on its own every time you unlock it (no "Sync now", no Phone link.cmd).
#   .\scripts\phone-link-autostart.ps1           set it up (again) and start it now
#   .\scripts\phone-link-autostart.ps1 -Remove   stop it and take it off
# To pair a new phone: run with -Remove, pair using Phone link.cmd (it shows the code), close it, then
# run this again. The protections are unchanged (docs/SECURITY.md, "Phone link"): TLS with the pinned
# certificate, a secret token per paired phone, and only home network and Tailscale addresses answered.
param([switch] $Remove)
$ErrorActionPreference = 'Stop'
$name = 'Money tracker - phone link'
$root = Split-Path $PSScriptRoot -Parent

function Stop-PhoneLink {
    Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
        Where-Object { $_.CommandLine -match 'spend\.jar"?\s+phone-link' } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
}

if ($Remove) {
    if (Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue) {
        Unregister-ScheduledTask -TaskName $name -Confirm:$false
    }
    Stop-PhoneLink
    Write-Host 'The phone link will no longer start at login, and is stopped.'
    return
}

$action = New-ScheduledTaskAction -Execute 'powershell.exe' -WorkingDirectory $root `
    -Argument "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$root\start.ps1`" phone-link"
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
# Runs as you, only while you are logged in, with no time limit; tried again if it stops by itself.
$settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Settings $settings -Principal $principal `
    -Description 'Money tracker phone link, so the phone app syncs by itself. See docs/PHONE-APP.md.' -Force | Out-Null

Stop-PhoneLink # a copy started by hand (Phone link.cmd) would hold the port
Start-ScheduledTask -TaskName $name
Write-Host "Set up: the phone link starts at every login. Started now. To take it off: .\scripts\phone-link-autostart.ps1 -Remove"
