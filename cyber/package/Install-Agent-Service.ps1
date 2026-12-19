# Configure and install the GameDesk Cyber PC Agent as an automatic Windows Service.
# First import the server certificate with Install-Server-Trust.ps1.
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ServerUrl,
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^\d{6}$')]
    [string]$PairingCode,
    [string]$DisplayName = $env:COMPUTERNAME,
    [string]$InstallDirectory = (Join-Path $env:ProgramFiles "GameDesk Cyber")
)

$ErrorActionPreference = "Stop"
$serviceName = "GameDeskCyberAgent"
$sourceAgent = Join-Path $PSScriptRoot "Agent"
$sourceLauncher = Join-Path $PSScriptRoot "Launcher"

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "Run this installer from an elevated PowerShell session."
}
if ($PSVersionTable.PSVersion.Major -lt 7) { throw "PowerShell 7 or later is required." }
if (-not (Test-Path (Join-Path $sourceAgent "GameDesk.Cyber.Agent.exe"))) {
    throw "Agent binaries were not found beside this installer: $sourceAgent"
}
if (-not (Test-Path (Join-Path $sourceLauncher "GameDesk.Cyber.Launcher.exe"))) {
    throw "Launcher binaries were not found beside this installer: $sourceLauncher"
}
$serverUri = $null
if (-not [Uri]::TryCreate($ServerUrl, [UriKind]::Absolute, [ref]$serverUri)) {
    throw "ServerUrl must be an absolute HTTPS URL."
}
if ($serverUri.Scheme -ne "https" -or [string]::IsNullOrWhiteSpace($serverUri.Host) -or
    -not [string]::IsNullOrWhiteSpace($serverUri.Query) -or
    -not [string]::IsNullOrWhiteSpace($serverUri.Fragment)) {
    throw "Production Agent installation requires an HTTPS URL without query or fragment."
}
if ([string]::IsNullOrWhiteSpace($DisplayName) -or $DisplayName.Length -gt 80) {
    throw "DisplayName must contain between 1 and 80 characters."
}

$agentDirectory = Join-Path $InstallDirectory "Agent"
$launcherDirectory = Join-Path $InstallDirectory "Launcher"
New-Item -ItemType Directory -Force -Path $InstallDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $agentDirectory | Out-Null
New-Item -ItemType Directory -Force -Path $launcherDirectory | Out-Null
Copy-Item -Path (Join-Path $sourceAgent "*") -Destination $agentDirectory -Recurse -Force
Copy-Item -Path (Join-Path $sourceLauncher "*") -Destination $launcherDirectory -Recurse -Force

# The customer can execute the Launcher but cannot replace its binaries.
& icacls.exe $launcherDirectory /inheritance:r /grant:r "*S-1-5-18:(OI)(CI)F" "*S-1-5-32-544:(OI)(CI)F" "*S-1-5-32-545:(OI)(CI)RX" /T /C | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not protect the GameDesk Launcher install directory." }
$settingsPath = Join-Path $agentDirectory "appsettings.json"
if (-not (Test-Path $settingsPath)) { throw "Agent appsettings.json is missing." }

$config = Get-Content -LiteralPath $settingsPath -Raw | ConvertFrom-Json
if ($null -eq $config.GameDeskCyber) { throw "Agent configuration is missing the GameDeskCyber section." }
$config.GameDeskCyber.ServerUrl = $serverUri.AbsoluteUri.TrimEnd("/")
$config.GameDeskCyber.PairingCode = $PairingCode
$config.GameDeskCyber.DisplayName = $DisplayName
$json = $config | ConvertTo-Json -Depth 16
[System.IO.File]::WriteAllText($settingsPath, $json, [System.Text.UTF8Encoding]::new($false))

# The Agent runs as LocalSystem because it must perform explicitly allowlisted device-level operations.
# Its device credential is protected with DPAPI CurrentUser under this service identity.
& icacls.exe $settingsPath /inheritance:r /grant:r "SYSTEM:(R)" "BUILTIN\Administrators:(F)" | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Could not restrict Agent configuration permissions." }

$agentExe = Join-Path $agentDirectory "GameDesk.Cyber.Agent.exe"
$existing = Get-Service -Name $serviceName -ErrorAction SilentlyContinue
if ($null -eq $existing) {
    & sc.exe create $serviceName 'binPath=' $agentExe 'DisplayName=' 'GameDesk Cyber PC Agent' 'start=' 'delayed-auto' 'obj=' 'LocalSystem'
    if ($LASTEXITCODE -ne 0) { throw "Could not create the Agent Windows Service." }
}
else {
    Stop-Service -Name $serviceName -Force -ErrorAction SilentlyContinue
    $existing.WaitForStatus("Stopped", [TimeSpan]::FromSeconds(30))
    & sc.exe config $serviceName 'binPath=' $agentExe 'DisplayName=' 'GameDesk Cyber PC Agent' 'start=' 'delayed-auto' 'obj=' 'LocalSystem'
    if ($LASTEXITCODE -ne 0) { throw "Could not update the Agent Windows Service." }
}

& sc.exe description $serviceName "GameDesk Cyber PC background Agent."
if ($LASTEXITCODE -ne 0) { throw "Could not set the Agent service description." }
& sc.exe failure $serviceName 'reset=' '86400' 'actions=' 'restart/5000/restart/30000/restart/60000'
if ($LASTEXITCODE -ne 0) { throw "Could not configure Agent service recovery actions." }
& sc.exe failureflag $serviceName 1
if ($LASTEXITCODE -ne 0) { throw "Could not enable Agent service failure actions." }

# Run the watchdog in the logged-on customer desktop. The UI is restarted if its
# process is terminated; the background Agent continues to own session/game cleanup.
$launcherExe = Join-Path $launcherDirectory "GameDesk.Cyber.Launcher.exe"
$commonStartup = [Environment]::GetFolderPath("CommonStartup")
$watchdogShortcutPath = Join-Path $commonStartup "GameDesk Cyber Launcher Watchdog.lnk"
$shell = New-Object -ComObject WScript.Shell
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
$watchdogSettings = New-ScheduledTaskSettingsSet -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName $watchdogTaskName -Action $watchdogAction -Trigger $watchdogTrigger -Principal $watchdogPrincipal -Settings $watchdogSettings -Description "Keeps the GameDesk Cyber customer Launcher running in each interactive user session." -Force | Out-Null

Start-Service -Name $serviceName
(Get-Service -Name $serviceName).WaitForStatus("Running", [TimeSpan]::FromSeconds(30))

Write-Host "GameDesk Cyber PC Agent service and customer Launcher watchdog installed." -ForegroundColor Green
Write-Host "Customer Launcher: $launcherExe"
Write-Host "The Agent is configured to connect to $($serverUri.AbsoluteUri)."
Write-Host "It will redeem the one-time pairing code, then persist its device credential using Windows DPAPI."
Write-Host "Confirm the PC changes to Online in Manager. Do not copy the enrolled identity.bin to another PC."
