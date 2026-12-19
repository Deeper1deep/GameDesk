$ErrorActionPreference = "Stop"

$cyberRoot = Split-Path -Parent $PSScriptRoot
$launcherRoot = Join-Path $cyberRoot "src/GameDesk.Cyber.Launcher"
$agentRoot = Join-Path $cyberRoot "src/GameDesk.Cyber.Agent"
$launcherTests = Join-Path $cyberRoot "tests/GameDesk.Cyber.Launcher.Tests/LauncherLifetimeTests.cs"
$agentTests = Join-Path $cyberRoot "tests/GameDesk.Cyber.Agent.Tests/LauncherStateStoreTests.cs"

$app = Get-Content -LiteralPath (Join-Path $launcherRoot "App.xaml.cs") -Raw
$gate = Get-Content -LiteralPath (Join-Path $launcherRoot "Services/LauncherInstanceGate.cs") -Raw
$window = Get-Content -LiteralPath (Join-Path $launcherRoot "MainWindow.xaml.cs") -Raw
$state = Get-Content -LiteralPath (Join-Path $agentRoot "Services/LauncherStateStore.cs") -Raw
$installer = Get-Content -LiteralPath (Join-Path $PSScriptRoot "Install-Manager.ps1") -Raw
$agentInstaller = Get-Content -LiteralPath (Join-Path $PSScriptRoot "Install-Agent-Service.ps1") -Raw
$kiosk = Get-Content -LiteralPath (Join-Path $PSScriptRoot "Set-CyberKioskShell.ps1") -Raw
$installerPaths = @(
    (Join-Path $PSScriptRoot "Install-Agent-Service.ps1"),
    (Join-Path $PSScriptRoot "Install-Manager.ps1")
)
foreach ($installerPath in $installerPaths) {
    $tokens = $null
    $parseErrors = $null
    [System.Management.Automation.Language.Parser]::ParseFile(
        $installerPath, [ref]$tokens, [ref]$parseErrors) | Out-Null
    if ($parseErrors.Count -gt 0) {
        throw "PowerShell parse errors in '$installerPath': $($parseErrors -join '; ')"
    }
}

$checks = @(
    @{ Name = "watchdog command mode"; Passed = $app.Contains('"--watchdog"') -and $app.Contains("EnsureUiStarted()") },
    @{ Name = "periodic launcher recovery"; Passed = $app.Contains("DispatcherTimer") -and $app.Contains("TimeSpan.FromSeconds(2)") },
    @{ Name = "process-owned UI running signal detection"; Passed = $gate.Contains("TryCreateUiRunningSignal") -and $gate.Contains("IsUiRunning") },
    @{ Name = "window close keeps background process alive"; Passed = $window.Contains("e.Cancel = true;") -and $window.Contains("Hide();") -and -not $window.Contains("StopGameAfterCloseAsync") },
    @{ Name = "session/game state restores the launcher window"; Passed = $window.Contains("ShouldShowWindow") -and $window.Contains("ActivationSignal") },
    @{ Name = "customer Agent installer includes interactive Launcher watchdog"; Passed = $agentInstaller.Contains('Join-Path $PSScriptRoot "Launcher"') -and $agentInstaller.Contains('GetFolderPath("CommonStartup")') -and $agentInstaller.Contains("New-ScheduledTaskTrigger -AtLogOn") -and $agentInstaller.Contains("--watchdog") -and $agentInstaller.Contains("-RestartCount 999") },
    @{ Name = "Manager installer also registers watchdog"; Passed = $installer.Contains('GetFolderPath("CommonStartup")') -and $installer.Contains("--watchdog") },
    @{ Name = "kiosk shell runs persistent watchdog"; Passed = $kiosk.Contains('" --watchdog') -and $kiosk.Contains("SetCustomShell") },
    @{ Name = "remaining time is server authoritative"; Passed = $state.Contains("RemainingMilliseconds: session.RemainingMilliseconds") -and -not $state.Contains("planned - session.ActiveMilliseconds") -and -not $window.Contains("DateTime.Now") },
    @{ Name = "launcher lifetime regression tests exist"; Passed = Test-Path -LiteralPath $launcherTests },
    @{ Name = "server-time countdown regression tests exist"; Passed = Test-Path -LiteralPath $agentTests }
)

$failed = @($checks | Where-Object { -not $_.Passed })
foreach ($check in $checks) {
    if ($check.Passed) {
        Write-Host "[PASS] $($check.Name)" -ForegroundColor Green
    } else {
        Write-Host "[FAIL] $($check.Name)" -ForegroundColor Red
    }
}
if ($failed.Count -gt 0) {
    throw "Launcher watchdog/time contract failed $($failed.Count) check(s)."
}
Write-Host "Launcher background lifetime and server-authoritative time contracts passed." -ForegroundColor Green
