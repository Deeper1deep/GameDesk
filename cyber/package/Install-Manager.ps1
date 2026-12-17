# Install the Windows Manager desktop application and create a Start Menu shortcut.
[CmdletBinding()]
param(
    [string]$InstallDirectory = (Join-Path $env:ProgramFiles "GameDesk Cyber")
)

$ErrorActionPreference = "Stop"
$sourceManager = Join-Path $PSScriptRoot "Manager"
$managerExeSource = Join-Path $sourceManager "GameDesk.Cyber.Manager.exe"

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run this installer from an elevated PowerShell session."
}
if (-not (Test-Path $managerExeSource)) {
    throw "Manager binaries were not found beside this installer: $sourceManager"
}

$managerDirectory = Join-Path $InstallDirectory "Manager"
New-Item -ItemType Directory -Force -Path $InstallDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $managerDirectory | Out-Null
Copy-Item -Path (Join-Path $sourceManager "*") -Destination $managerDirectory -Recurse -Force

$managerExe = Join-Path $managerDirectory "GameDesk.Cyber.Manager.exe"
$startMenu = Join-Path ([Environment]::GetFolderPath("CommonPrograms")) "GameDesk Cyber"
New-Item -ItemType Directory -Force -Path $startMenu | Out-Null
$shortcutPath = Join-Path $startMenu "GameDesk Cyber Manager.lnk"
$shell = New-Object -ComObject WScript.Shell
$shortcut = $shell.CreateShortcut($shortcutPath)
$shortcut.TargetPath = $managerExe
$shortcut.WorkingDirectory = $managerDirectory
$shortcut.Description = "GameDesk Cyber shop Manager"
$shortcut.Save()

Write-Host "GameDesk Cyber Manager installed." -ForegroundColor Green
Write-Host "Start Menu shortcut: $shortcutPath"
Write-Host "Enter the HTTPS server URL on the Manager sign-in screen."
