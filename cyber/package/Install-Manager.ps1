# Install the Windows Manager desktop application and create a Start Menu shortcut.
[CmdletBinding()]
param(
    [string]$InstallDirectory = (Join-Path $env:ProgramFiles "GameDesk Cyber")
)

$ErrorActionPreference = "Stop"
$sourceManager = Join-Path $PSScriptRoot "Manager"
$managerExeSource = Join-Path $sourceManager "GameDesk.Cyber.Manager.exe"
$sourceLauncher = Join-Path $PSScriptRoot "Launcher"
$launcherExeSource = Join-Path $sourceLauncher "GameDesk.Cyber.Launcher.exe"

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run this installer from an elevated PowerShell session."
}
if (-not (Test-Path $managerExeSource)) {
    throw "Manager binaries were not found beside this installer: $sourceManager"
}
if (-not (Test-Path $launcherExeSource)) {
    throw "Launcher binaries were not found beside this installer: $sourceLauncher"
}

$managerDirectory = Join-Path $InstallDirectory "Manager"
$launcherDirectory = Join-Path $InstallDirectory "Launcher"
New-Item -ItemType Directory -Force -Path $InstallDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $managerDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $launcherDirectory | Out-Null
Copy-Item -Path (Join-Path $sourceManager "*") -Destination $managerDirectory -Recurse -Force
Copy-Item -Path (Join-Path $sourceLauncher "*") -Destination $launcherDirectory -Recurse -Force

# Customer sessions may read/execute the Launcher, but cannot replace its binaries.
& icacls.exe $launcherDirectory /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /T /C | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not protect the GameDesk Launcher install directory." }

$managerExe = Join-Path $managerDirectory "GameDesk.Cyber.Manager.exe"
$launcherExe = Join-Path $launcherDirectory "GameDesk.Cyber.Launcher.exe"
$startMenu = Join-Path ([Environment]::GetFolderPath("CommonPrograms")) "GameDesk Cyber"
New-Item -ItemType Directory -Force -Path $startMenu | Out-Null
$shortcutPath = Join-Path $startMenu "GameDesk Cyber Manager.lnk"
$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($shortcutPath)
$shortcut.TargetPath = $managerExe
$shortcut.WorkingDirectory = $managerDirectory
$shortcut.Description = "GameDesk Cyber shop Manager"
$shortcut.Save()

# Start a hidden per-user watchdog at every interactive logon. It keeps the customer
# Launcher alive and restarts the UI if its process is terminated unexpectedly.
$commonStartup = [Environment]::GetFolderPath("CommonStartup")
$watchdogShortcutPath = Join-Path $commonStartup "GameDesk Cyber Launcher Watchdog.lnk"
$watchdogShortcut = $shell.CreateShortcut($watchdogShortcutPath)
$watchdogShortcut.TargetPath = $launcherExe
$watchdogShortcut.Arguments = "--watchdog"
$watchdogShortcut.WorkingDirectory = $launcherDirectory
$watchdogShortcut.Description = "GameDesk Cyber customer Launcher background watchdog"
$watchdogShortcut.Save()

$watchdogTaskName = "GameDeskCyberLauncherWatchdog"
$watchdogAction = New-ScheduledTaskAction -Execute $launcherExe -Argument "--watchdog" -WorkingDirectory $launcherDirectory
$watchdogTrigger = New-ScheduledTaskTrigger -AtLogOn
$watchdogPrincipal = New-ScheduledTaskPrincipal -GroupId "S-1-5-32-545" -RunLevel Limited
$watchdogSettings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Seconds 10) -MultipleInstances IgnoreNew -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName $watchdogTaskName -Action $watchdogAction -Trigger $watchdogTrigger -Principal $watchdogPrincipal -Settings $watchdogSettings -Description "Keeps the GameDesk Cyber customer Launcher running in each interactive user session." -Force | Out-Null

Write-Host "GameDesk Cyber Manager and Launcher installed." -ForegroundColor Green
Write-Host "Start Menu shortcut: $shortcutPath"
Write-Host "Customer Launcher: $launcherExe"
Write-Host "Enter the HTTPS server URL on the Manager sign-in screen."
Write-Host "The Launcher directory grants standard users read/execute access only."
