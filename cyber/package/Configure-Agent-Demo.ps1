# Configure and run the GameDesk Cyber Agent for a same-PC local demo.
# This does not install a Windows service. Run it as the same Windows account that
# will own the Agent identity because the device credential is protected with DPAPI CurrentUser.
[CmdletBinding()]
param(
    [ValidateRange(1024, 65535)]
    [int]$LoopbackPort = 5180
)

$ErrorActionPreference = "Stop"

$agentDirectory = Join-Path $PSScriptRoot "Agent"
$agentExe = Join-Path $agentDirectory "GameDesk.Cyber.Agent.exe"
$settingsPath = Join-Path $agentDirectory "appsettings.json"

if (-not (Test-Path $agentExe)) {
    throw "Agent executable is missing: $agentExe"
}
if (-not (Test-Path $settingsPath)) {
    throw "Agent appsettings.json is missing: $settingsPath"
}

$pairingCode = (Read-Host "Enter the 6-digit PC pairing code shown in Cyber Manager").Trim()
if ($pairingCode -notmatch '^\d{6}$') {
    throw "The pairing code must contain exactly six digits."
}

$defaultServerUrl = "http://127.0.0.1:$LoopbackPort"
$serverInput = Read-Host "Server URL [$defaultServerUrl]"
$serverUrl = if ([string]::IsNullOrWhiteSpace($serverInput)) { $defaultServerUrl } else { $serverInput.Trim() }

try {
    $serverUri = [Uri]$serverUrl
}
catch {
    throw "Enter a valid absolute HTTP or HTTPS server URL."
}

if (-not $serverUri.IsAbsoluteUri -or
    ($serverUri.Scheme -ne "http" -and $serverUri.Scheme -ne "https")) {
    throw "Enter a valid absolute HTTP or HTTPS server URL."
}
if ($serverUri.Scheme -eq "http" -and -not $serverUri.IsLoopback) {
    throw "Remote Agent connections require HTTPS. Plain HTTP is allowed only for loopback testing."
}

$displayInput = Read-Host "PC display name [$env:COMPUTERNAME]"
$displayName = if ([string]::IsNullOrWhiteSpace($displayInput)) { $env:COMPUTERNAME } else { $displayInput.Trim() }

$config = Get-Content -Path $settingsPath -Raw | ConvertFrom-Json
if ($null -eq $config.GameDeskCyber) {
    throw "The Agent settings file does not contain the GameDeskCyber section."
}

$config.GameDeskCyber.ServerUrl = $serverUri.AbsoluteUri.TrimEnd("/")
$config.GameDeskCyber.PairingCode = $pairingCode
$config.GameDeskCyber.DisplayName = $displayName

$utf8NoBom = [System.Text.UTF8Encoding]::new($false)
$configJson = $config | ConvertTo-Json -Depth 12
[System.IO.File]::WriteAllText($settingsPath, $configJson, $utf8NoBom)

Write-Host ""
Write-Host "Starting the Agent for this local demo..." -ForegroundColor Cyan
Write-Host "Keep this window open while the PC is connected." -ForegroundColor Yellow
Write-Host "The Agent will redeem the one-time pairing code and store its credential using Windows DPAPI." -ForegroundColor Yellow
Write-Host "Run this script under the Windows account that will run the Agent." -ForegroundColor Yellow
Write-Host ""

Push-Location $agentDirectory
try {
    & $agentExe
}
finally {
    Pop-Location
}
