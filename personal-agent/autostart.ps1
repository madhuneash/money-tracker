# Starts the personal agent's read-only Money tracker tools by itself each time you log in to Windows, with no window.
# They listen only on the private network between Windows and WSL, and only with data\personal-agent-token.txt.
#   .\personal-agent\autostart.ps1           set it up (again) and start it now
#   .\personal-agent\autostart.ps1 -Remove   stop it and take it off
# Deleting data\personal-agent-token.txt still switches the agent's access off, even while this is set up.
param([switch] $Remove)
$ErrorActionPreference = 'Stop'
$name = 'Money tracker - personal agent tools'
$root = Split-Path $PSScriptRoot -Parent

function Stop-AgentTools {
    Get-CimInstance Win32_Process -Filter "Name='java.exe'" |
        Where-Object { $_.CommandLine -match 'spend\.jar"?\s+personal-agent' } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force }
}

if ($Remove) {
    if (Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue) {
        Unregister-ScheduledTask -TaskName $name -Confirm:$false
    }
    Stop-AgentTools
    Write-Host 'The personal agent tools will no longer start at login, and are stopped.'
    return
}

$action = New-ScheduledTaskAction -Execute 'powershell.exe' -WorkingDirectory $root `
    -Argument "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$root\start.ps1`" personal-agent"
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
# Runs as you, only while you are logged in, with no time limit; tried again if it stops by itself.
$settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
$principal = New-ScheduledTaskPrincipal -UserId "$env:USERDOMAIN\$env:USERNAME" -LogonType Interactive -RunLevel Limited
Register-ScheduledTask -TaskName $name -Action $action -Trigger $trigger -Settings $settings -Principal $principal `
    -Description 'Read-only Money tracker tools for a personal agent in WSL. See docs/ASSISTANT.md.' -Force | Out-Null

Stop-AgentTools # a copy started by hand would hold the port
Start-ScheduledTask -TaskName $name
Write-Host "Set up: the personal agent tools start at every login. Started now. To take it off: .\personal-agent\autostart.ps1 -Remove"
