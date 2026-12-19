# Integration test for the real Windows Server Service installer.
# Runs only on an ephemeral Windows CI runner.
$ErrorActionPreference = "Stop"
$root = Join-Path $env:RUNNER_TEMP "GameDeskCyberServerServiceTest"
$packageRoot = Join-Path $root "Package"
$installRoot = Join-Path $root "Installed"
$serverSource = Join-Path $packageRoot "Server"
$serverProject = Join-Path $PSScriptRoot "..\src\GameDesk.Cyber.Server\GameDesk.Cyber.Server.csproj"
$installerSource = Join-Path $PSScriptRoot "Install-Server-Service.ps1"
$trustInstallerSource = Join-Path $PSScriptRoot "Install-Server-Trust.ps1"
$serverName = "GameDeskCyberServer"
$port = 55439
$firewallRule = "GameDesk Cyber HTTPS $port"
$serviceRegistryPath = "HKLM:\SYSTEM\CurrentControlSet\Services\$serverName"
$certificate = $null
$importedCertificate = $null
$serviceCreated = $false
$firewallCreated = $false
$dataRoot = Join-Path $env:ProgramData "GameDesk\Cyber"
$dataRootExisted = Test-Path $dataRoot
$agentInstallDirectory = $null

$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw "The Windows CI service integration test requires an elevated runner."
}

try {
    New-Item -ItemType Directory -Force -Path $serverSource | Out-Null
    $publishArgs = @(
        "publish", $serverProject,
        "--configuration", "Release",
        "--runtime", "win-x64",
        "--self-contained", "true",
        "-p:PublishSingleFile=false",
        "-p:PublishTrimmed=false",
        "-o", $serverSource
    )
    & dotnet @publishArgs
    if ($LASTEXITCODE -ne 0) { throw "Self-contained Server publish failed with exit code $LASTEXITCODE." }

    Copy-Item -LiteralPath $installerSource -Destination (Join-Path $packageRoot "Install-Server-Service.ps1")
    Copy-Item -LiteralPath $trustInstallerSource -Destination (Join-Path $packageRoot "Install-Server-Trust.ps1")
    foreach ($backupScript in @("CyberBackup.Compatibility.ps1", "CyberBackup.Common.ps1", "Backup-Cyber.ps1", "Test-CyberBackup.ps1", "Restore-Cyber.ps1")) {
        Copy-Item -LiteralPath (Join-Path $PSScriptRoot $backupScript) -Destination (Join-Path $packageRoot $backupScript)
    }
    Copy-Item -LiteralPath (Join-Path $PSScriptRoot "Get-CyberDiagnostics.ps1") -Destination (Join-Path $packageRoot "Get-CyberDiagnostics.ps1")
    . (Join-Path $packageRoot "CyberBackup.Common.ps1")
    $serverExe = Join-Path $serverSource "GameDesk.Cyber.Server.exe"
    if (-not (Test-Path $serverExe)) { throw "Self-contained Server executable was not produced." }

    try {
        & (Join-Path $packageRoot "Install-Server-Service.ps1") -InstallDirectory $installRoot -ServerDnsName "localhost" -Port $port
    }
    catch {
        $installFailure = $_
        Write-Host "===== Service startup failure diagnostics =====" -ForegroundColor Red
        Get-WinEvent -LogName System -MaxEvents 15 -ErrorAction Continue | Format-List TimeCreated,ProviderName,Id,Message | Out-String | Write-Host
        Write-Host "===== sc.exe qc ====="
        & sc.exe qc $serverName 2>&1 | Out-String | Write-Host
        Write-Host "===== sc.exe queryex ====="
        & sc.exe queryex $serverName 2>&1 | Out-String | Write-Host
        $nativeService = Get-CimInstance Win32_Service -Filter "Name='$serverName'" -ErrorAction SilentlyContinue
        if ($null -ne $nativeService) {
            Write-Host "Service exit codes: Win32ExitCode=$($nativeService.ExitCode); ServiceSpecificExitCode=$($nativeService.ServiceSpecificExitCode)"
            $code = [int]$nativeService.ExitCode
            if ($code -ne 0) { & net.exe helpmsg $code 2>&1 | Out-String | Write-Host }
            $specificCode = [int]$nativeService.ServiceSpecificExitCode
            if ($specificCode -ne 0) { & net.exe helpmsg $specificCode 2>&1 | Out-String | Write-Host }
        }
        $probeRoot = Join-Path $root "LocalServiceProbe"
        New-Item -ItemType Directory -Force -Path $probeRoot | Out-Null
        & icacls.exe $probeRoot /grant "*S-1-5-19:(OI)(CI)M" | Out-Null
        $probeScript = Join-Path $probeRoot "Run-Server-Probe.ps1"
        $probeStdout = Join-Path $probeRoot "server.stdout.log"
        $probeStderr = Join-Path $probeRoot "server.stderr.log"
        $probeResult = Join-Path $probeRoot "server.result.log"
        $probeContent = @'
$ErrorActionPreference = "Stop"
$serviceKey = "HKLM:\SYSTEM\CurrentControlSet\Services\GameDeskCyberServer"
$serviceEnvironment = @((Get-ItemProperty -Path $serviceKey -Name Environment -ErrorAction Stop).Environment)
foreach ($entry in $serviceEnvironment) {
    $separator = $entry.IndexOf("=")
    if ($separator -gt 0) { [Environment]::SetEnvironmentVariable($entry.Substring(0, $separator), $entry.Substring($separator + 1), "Process") }
}
$probeRoot = $PSScriptRoot
$installRoot = Join-Path (Split-Path -Parent $probeRoot) "Installed"
$exe = Join-Path $installRoot "Server\GameDesk.Cyber.Server.exe"
$stdout = Join-Path $probeRoot "server.stdout.log"
$stderr = Join-Path $probeRoot "server.stderr.log"
$result = Join-Path $probeRoot "server.result.log"
try {
    $process = Start-Process -FilePath $exe -WorkingDirectory (Split-Path -Parent $exe) -PassThru -RedirectStandardOutput $stdout -RedirectStandardError $stderr
    Start-Sleep -Seconds 15
    $process.Refresh()
    if ($process.HasExited) { [IO.File]::WriteAllText($result, "Exited with code $($process.ExitCode)") }
    else { [IO.File]::WriteAllText($result, "Still running after 15 seconds; stopping diagnostic process."); Stop-Process -Id $process.Id -Force }
}
catch { [IO.File]::WriteAllText($result, ($_ | Out-String)); throw }
'@
        Set-Content -LiteralPath $probeScript -Value $probeContent -Encoding utf8
        $taskName = "GameDeskCyberLocalServiceProbe-" + [Guid]::NewGuid().ToString("N")
        $probePowerShell = if ($PSVersionTable.PSEdition -eq "Core") { Join-Path $PSHOME "pwsh.exe" } else { Join-Path $env:SystemRoot "System32\WindowsPowerShell\v1.0\powershell.exe" }
        try {
            $action = New-ScheduledTaskAction -Execute $probePowerShell -Argument ("-NoProfile -NonInteractive -ExecutionPolicy Bypass -File `"{0}`"" -f $probeScript)
            $taskPrincipal = New-ScheduledTaskPrincipal -UserId "NT AUTHORITY\LOCAL SERVICE" -LogonType ServiceAccount -RunLevel Limited
            Register-ScheduledTask -TaskName $taskName -Action $action -Principal $taskPrincipal -Force | Out-Null
            Start-ScheduledTask -TaskName $taskName
            $deadline = (Get-Date).AddSeconds(45)
            do { Start-Sleep -Milliseconds 500; $taskState = (Get-ScheduledTask -TaskName $taskName).State } while ($taskState -eq "Running" -and (Get-Date) -lt $deadline)
            Write-Host "LocalService direct EXE probe task state: $taskState"
        }
        catch { Write-Host "LocalService direct EXE probe could not run: $($_ | Out-String)" -ForegroundColor Red }
        finally {
            Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
        }
        if (Test-Path $probeResult) { Write-Host "LocalService probe result: $(Get-Content -LiteralPath $probeResult -Raw)" }
        if (Test-Path $probeStdout) { Write-Host "LocalService stdout:`n$(Get-Content -LiteralPath $probeStdout -Raw)" }
        if (Test-Path $probeStderr) { Write-Host "LocalService stderr:`n$(Get-Content -LiteralPath $probeStderr -Raw)" }
        throw $installFailure
    }
    $serviceCreated = $true
    $firewallCreated = $true

    $service = Get-CimInstance Win32_Service -Filter "Name='GameDeskCyberServer'"
    if ($null -eq $service) { throw "The installer did not create the GameDesk Cyber Server service." }
    if ($service.State -ne "Running") { throw "The server service is not running after installation." }
    if ($service.StartMode -ne "Auto") { throw "The server service is not configured for automatic startup." }
    if ($service.StartName -ne "NT AUTHORITY\LocalService") {
        throw "The server service is not running under the restricted LocalService account: $($service.StartName)"
    }

    $serviceEnvironment = (Get-ItemProperty -Path $serviceRegistryPath -Name Environment).Environment
    if ($serviceEnvironment -notcontains "GameDesk__Cyber__Network__Mode=Lan") {
        throw "The installed service does not have LAN mode configured."
    }
    if ($serviceEnvironment -notcontains "GameDesk__Cyber__Network__Port=$port") {
        throw "The installed service does not have the configured LAN port."
    }

    $certificatePath = Join-Path $installRoot "GameDeskCyberServer.cer"
    if (-not (Test-Path $certificatePath)) { throw "The installer did not export its public TLS certificate." }
    $certificate = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new($certificatePath)
    if ($certificate.HasPrivateKey) { throw "The exported client certificate unexpectedly contains a private key." }
    if ($certificate.Subject -ne $certificate.Issuer) { throw "The server certificate is not self-signed." }

    & (Join-Path $packageRoot "Install-Server-Trust.ps1") -CertificatePath $certificatePath -ExpectedThumbprint $certificate.Thumbprint
    $importedCertificate = Get-ChildItem Cert:\LocalMachine\Root |
        Where-Object { $_.Thumbprint -eq $certificate.Thumbprint } |
        Select-Object -First 1
    if ($null -eq $importedCertificate) { throw "The trust installer did not import the public server certificate." }

    $httpsUrl = "https://localhost:$port/health/ready"
    $ready = $false
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        try {
            $health = Invoke-RestMethod -Uri $httpsUrl -TimeoutSec 3
            if ($health.status -eq "ready") { $ready = $true; break }
        }
        catch { Start-Sleep -Seconds 1 }
    }
    if (-not $ready) { throw "The installed Windows Service did not become healthy over HTTPS." }

    # The database directory itself must not grant BUILTIN\Users Read.
    $databaseDirectory = Join-Path $env:ProgramData "GameDesk\Cyber"
    $databaseDirectoryAcl = Get-Acl -LiteralPath $databaseDirectory
    $usersReadRules = @($databaseDirectoryAcl.Access | Where-Object {
        $_.IdentityReference.Value -in @("BUILTIN\Users", "*S-1-5-32-545") -and
        $_.AccessControlType -eq [System.Security.AccessControl.AccessControlType]::Allow -and
        (($_.FileSystemRights -band [System.Security.AccessControl.FileSystemRights]::Read) -ne 0 -or
         ($_.FileSystemRights -band [System.Security.AccessControl.FileSystemRights]::ReadAndExecute) -ne 0 -or
         ($_.FileSystemRights -band [System.Security.AccessControl.FileSystemRights]::FullControl) -ne 0)
    })
    if ($usersReadRules.Count -gt 0) { throw "The database directory still grants BUILTIN\Users Read access." }

    # Verify the ProgramData root no longer inherits broad local-user access.
    $dataRootAcl = Get-Acl -LiteralPath $dataRoot
    if ($dataRootAcl.AreAccessRulesProtected -ne $true) {
        throw "The Cyber ProgramData directory still inherits permissions."
    }
    $allowedDataPrincipals = @(
        "NT AUTHORITY\SYSTEM",
        "NT AUTHORITY\LOCAL SERVICE",
        "BUILTIN\Administrators",
        "NT SERVICE\GameDeskCyberServer"
    )
    $unsafeDataPrincipals = @(
        "BUILTIN\Users",
        "Everyone",
        "NT AUTHORITY\Authenticated Users"
    )
    $allowedDataRules = @($dataRootAcl.Access | Where-Object {
        $_.AccessControlType -eq [System.Security.AccessControl.AccessControlType]::Allow
    })
    foreach ($unsafePrincipal in $unsafeDataPrincipals) {
        if ($allowedDataRules | Where-Object { $_.IdentityReference.Value -eq $unsafePrincipal }) {
            throw "The Cyber ProgramData directory still grants access to $unsafePrincipal."
        }
    }
    foreach ($requiredPrincipal in $allowedDataPrincipals) {
        if (-not ($allowedDataRules | Where-Object { $_.IdentityReference.Value -eq $requiredPrincipal })) {
            throw "The Cyber ProgramData directory is missing the required $requiredPrincipal ACL."
        }
    }
    $requiredRights = [ordered]@{
        "NT AUTHORITY\SYSTEM" = [System.Security.AccessControl.FileSystemRights]::FullControl
        "BUILTIN\Administrators" = [System.Security.AccessControl.FileSystemRights]::FullControl
        "NT AUTHORITY\LOCAL SERVICE" = [System.Security.AccessControl.FileSystemRights]::Modify
        "NT SERVICE\GameDeskCyberServer" = [System.Security.AccessControl.FileSystemRights]::Modify
    }
    foreach ($requiredEntry in $requiredRights.GetEnumerator()) {
        $requiredMask = [System.Security.AccessControl.FileSystemRights]$requiredEntry.Value
        $matchingRules = @($allowedDataRules | Where-Object {
            $_.IdentityReference.Value -eq $requiredEntry.Key -and
            (($_.FileSystemRights -band $requiredMask) -eq $requiredMask)
        })
        if ($matchingRules.Count -eq 0) {
            throw "The Cyber ProgramData directory is missing $requiredMask access for $($requiredEntry.Key)."
        }
    }

    $firewall = Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction Stop
    if ($firewall.Direction -ne "Inbound" -or $firewall.Action -ne "Allow") {
        throw "The installer firewall rule has an unexpected direction or action."
    }
    $addressFilter = $firewall | Get-NetFirewallAddressFilter
    if ($addressFilter.RemoteAddress -notcontains "LocalSubnet") {
        throw "The installer firewall rule is not restricted to the local subnet."
    }

    # Exercise a complete service stop/copy/hash/restore/restart cycle using actual SQLite and Game Depot paths.
    $gameDepotRoot = Join-Path $dataRoot "GameDepot"
    New-Item -ItemType Directory -Force -Path $gameDepotRoot | Out-Null
    $sentinelPath = Join-Path $gameDepotRoot "backup-restore-smoke.txt"
    $extraPath = Join-Path $gameDepotRoot "must-be-removed-by-mirror.txt"
    $baselineText = "before-backup-" + [Guid]::NewGuid().ToString("N")
    [System.IO.File]::WriteAllText($sentinelPath, $baselineText, [System.Text.UTF8Encoding]::new($false))

    $backupRoot = Join-Path $root "Backups"
    $backupScript = Join-Path $packageRoot "Backup-Cyber.ps1"
    $verifyScript = Join-Path $packageRoot "Test-CyberBackup.ps1"
    $restoreScript = Join-Path $packageRoot "Restore-Cyber.ps1"
    $backupOutput = @(& $backupScript -DestinationRoot $backupRoot -ServiceName $serverName)
    $backupPaths = @($backupOutput | Where-Object { $_ -is [string] -and (Test-Path -LiteralPath $_ -PathType Container) })
    if ($backupPaths.Count -eq 0) { throw "Backup-Cyber did not return a backup folder path." }
    $backupPath = [string]$backupPaths[-1]

    & $verifyScript -BackupPath $backupPath | Out-Null

    # Prove that integrity validation rejects a changed backup file before restore.
    $corruptCopy = Join-Path $root "CorruptBackup"
    Copy-Item -LiteralPath $backupPath -Destination $corruptCopy -Recurse
    $corruptSentinel = Join-Path $corruptCopy "GameDepot\backup-restore-smoke.txt"
    [System.IO.File]::AppendAllText($corruptSentinel, "-tampered")
    $tamperRejected = $false
    try {
        & $verifyScript -BackupPath $corruptCopy | Out-Null
    }
    catch {
        $tamperRejected = $true
    }
    if (-not $tamperRejected) { throw "Backup verification accepted a tampered Game Depot file." }
    Remove-Item -LiteralPath $corruptCopy -Recurse -Force

    # Mutate live data. Restore must reinstate the original and remove files absent from the manifest.
    [System.IO.File]::WriteAllText($sentinelPath, "after-backup", [System.Text.UTF8Encoding]::new($false))
    [System.IO.File]::WriteAllText($extraPath, "remove-me", [System.Text.UTF8Encoding]::new($false))

    $rollbackRoot = Join-Path $root "RestoreRollback"
    & $restoreScript -BackupPath $backupPath -ServiceName $serverName -RollbackRoot $rollbackRoot | Out-Null
    $restoredText = [System.IO.File]::ReadAllText($sentinelPath)
    if ($restoredText -ne $baselineText) { throw "Restore did not reinstate the pre-backup Game Depot file." }
    if (Test-Path -LiteralPath $extraPath) { throw "Restore did not remove a file that was absent from the backup." }
    & $verifyScript -BackupPath $backupPath | Out-Null

    $serviceAfterRestore = Get-Service -Name $serverName -ErrorAction Stop
    if ($serviceAfterRestore.Status -ne [System.ServiceProcess.ServiceControllerStatus]::Running) {
        throw "The Server service did not return to its original Running state after backup/restore."
    }
    if (-not (Test-CyberServerHealth -ServiceName $serverName -TimeoutSeconds 60)) {
        throw "The Server service did not pass HTTPS health after backup/restore."
    }
    $rollbackBackups = @(Get-ChildItem -LiteralPath $rollbackRoot -Directory -ErrorAction SilentlyContinue)
    if ($rollbackBackups.Count -eq 0) { throw "Restore did not retain its automatic pre-restore rollback backup." }

    # Diagnostics must not disclose any secret added to the service registry environment.
    $originalServiceEnvironment = @((Get-ItemProperty -Path $serviceRegistryPath -Name Environment).Environment)
    $secretCanary = "GD_SECRET_DIAGNOSTIC_CANARY_" + [Guid]::NewGuid().ToString("N")
    try {
        $environmentWithCanary = @($originalServiceEnvironment) + @("GameDesk__Cyber__BootstrapSecret=$secretCanary")
        Set-ItemProperty -Path $serviceRegistryPath -Name Environment -Value $environmentWithCanary
        $diagnosticsPath = Join-Path $root "diagnostics.json"
        & (Join-Path $packageRoot "Get-CyberDiagnostics.ps1") -ServiceName $serverName -OutputPath $diagnosticsPath | Out-Null
        $diagnosticsJson = Get-Content -LiteralPath $diagnosticsPath -Raw
        if ($diagnosticsJson.Contains($secretCanary)) {
            throw "The diagnostic report leaked the injected bootstrap-secret canary."
        }
        if (-not $diagnosticsJson.Contains('"healthReady": true')) {
            throw "The diagnostic report did not include the successful Server health check."
        }
    }
    finally {
        Set-ItemProperty -Path $serviceRegistryPath -Name Environment -Value $originalServiceEnvironment
        Remove-Item -LiteralPath (Join-Path $root "diagnostics.json") -Force -ErrorAction SilentlyContinue
    }

    # Exercise the real Agent installer and LocalSystem Windows Service on the same runner.
    $agentProject = Join-Path $PSScriptRoot "..\src\GameDesk.Cyber.Agent\GameDesk.Cyber.Agent.csproj"
    $agentSource = Join-Path $packageRoot "Agent"
    $agentInstallDirectory = Join-Path $root "AgentInstalled"
    $agentInstaller = Join-Path $packageRoot "Install-Agent-Service.ps1"
    $launcherProject = Join-Path $PSScriptRoot "..\src\GameDesk.Cyber.Launcher\GameDesk.Cyber.Launcher.csproj"
    $launcherSource = Join-Path $packageRoot "Launcher"
    New-Item -ItemType Directory -Force -Path $agentSource | Out-Null
    New-Item -ItemType Directory -Force -Path $launcherSource | Out-Null

    $agentPublishArgs = @(
        "publish", $agentProject,
        "--configuration", "Release",
        "--runtime", "win-x64",
        "--self-contained", "true",
        "-p:PublishSingleFile=false",
        "-p:PublishTrimmed=false",
        "-o", $agentSource
    )
    & dotnet @agentPublishArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Self-contained Agent publish failed with exit code $LASTEXITCODE."
    }
    if (-not (Test-Path (Join-Path $agentSource "GameDesk.Cyber.Agent.exe"))) {
        throw "Self-contained Agent executable was not produced."
    }

    $launcherPublishArgs = @(
        "publish", $launcherProject,
        "--configuration", "Release",
        "--runtime", "win-x64",
        "--self-contained", "true",
        "-p:PublishSingleFile=false",
        "-p:PublishTrimmed=false",
        "-o", $launcherSource
    )
    & dotnet @launcherPublishArgs
    if ($LASTEXITCODE -ne 0) {
        throw "Self-contained Launcher publish failed with exit code $LASTEXITCODE."
    }
    $expectedLauncher = Join-Path $launcherSource "GameDesk.Cyber.Launcher.exe"
    if (-not (Test-Path -LiteralPath $expectedLauncher -PathType Leaf)) {
        throw "Launcher publish did not produce the required package file: $expectedLauncher"
    }

    Copy-Item -LiteralPath (Join-Path $PSScriptRoot "Install-Agent-Service.ps1") -Destination $agentInstaller
    if (-not (Test-Path -LiteralPath (Join-Path $packageRoot "Launcher\GameDesk.Cyber.Launcher.exe") -PathType Leaf)) {
        throw "Agent installer preflight failed: Package\\Launcher\\GameDesk.Cyber.Launcher.exe is missing."
    }

    # This invalid code keeps the Agent in its supported retry state while
    # the test verifies service hosting, HTTPS settings, and file permissions.
    & $agentInstaller -ServerUrl "https://localhost:$port" -PairingCode "999999" -DisplayName "CI Agent Service" -InstallDirectory $agentInstallDirectory

    $agentService = Get-CimInstance Win32_Service -Filter "Name='GameDeskCyberAgent'"
    if ($null -eq $agentService) {
        throw "The installer did not create the Agent Windows Service."
    }
    if ($agentService.State -ne "Running") {
        throw "The Agent service is not running after installation."
    }
    if ($agentService.StartMode -ne "Auto") {
        throw "The Agent service is not configured for automatic startup."
    }
    if ($agentService.StartName -notin @("LocalSystem", "NT AUTHORITY\SYSTEM")) {
        throw "The Agent service is not running as LocalSystem: $($agentService.StartName)"
    }

    $agentSettingsPath = Join-Path $agentInstallDirectory "Agent\appsettings.json"
    if (-not (Test-Path -LiteralPath $agentSettingsPath -PathType Leaf)) {
        throw "The Agent installer did not create appsettings.json."
    }
    $agentSettings = Get-Content -LiteralPath $agentSettingsPath -Raw | ConvertFrom-Json
    if ($agentSettings.GameDeskCyber.ServerUrl -ne "https://localhost:$port" -or
        $agentSettings.GameDeskCyber.DisplayName -ne "CI Agent Service" -or
        $agentSettings.GameDeskCyber.PairingCode -ne "999999") {
        throw "The Agent installer did not persist the expected enrollment configuration."
    }

    $agentSettingsAcl = Get-Acl -LiteralPath $agentSettingsPath
    $unsafePrincipals = @("BUILTIN\Users", "Everyone", "NT AUTHORITY\Authenticated Users")
    foreach ($accessRule in $agentSettingsAcl.Access) {
        if ($accessRule.AccessControlType -eq [System.Security.AccessControl.AccessControlType]::Allow -and
            $accessRule.IdentityReference.Value -in $unsafePrincipals) {
            throw "The Agent appsettings file grants access to an untrusted local group: $($accessRule.IdentityReference.Value)"
        }
    }

    Write-Host "Windows Agent Service installation and restricted configuration ACLs passed." -ForegroundColor Green

    Write-Host "Windows Server Service, HTTPS, backup, integrity, restore, rollback, and redacted diagnostics smoke tests passed." -ForegroundColor Green
}
finally {
    if (Get-Service -Name "GameDeskCyberAgent" -ErrorAction SilentlyContinue) {
        Stop-Service -Name "GameDeskCyberAgent" -Force -ErrorAction SilentlyContinue
        $agentStopped = Get-Service -Name "GameDeskCyberAgent" -ErrorAction SilentlyContinue
        if ($null -ne $agentStopped) {
            try { $agentStopped.WaitForStatus("Stopped", [TimeSpan]::FromSeconds(30)) } catch { }
        }
        $agentNative = Get-CimInstance Win32_Service -Filter "Name='GameDeskCyberAgent'" -ErrorAction SilentlyContinue
        if ($null -ne $agentNative -and [uint32]$agentNative.ProcessId -gt 0) {
            try {
                $agentProcess = [System.Diagnostics.Process]::GetProcessById([int]$agentNative.ProcessId)
                if (-not $agentProcess.WaitForExit(10000)) {
                    throw "Agent service process did not exit during test cleanup."
                }
                $agentProcess.Dispose()
            }
            catch [System.ArgumentException] { }
        }
        & sc.exe delete "GameDeskCyberAgent" | Out-Null
    }
    if ($null -ne $agentInstallDirectory -and (Test-Path -LiteralPath $agentInstallDirectory)) {
        Remove-Item -LiteralPath $agentInstallDirectory -Recurse -Force -ErrorAction SilentlyContinue
    }

    if ($serviceCreated -or (Get-Service -Name $serverName -ErrorAction SilentlyContinue)) {
        Stop-Service -Name $serverName -Force -ErrorAction SilentlyContinue
        $stoppedService = Get-Service -Name $serverName -ErrorAction SilentlyContinue
        if ($null -ne $stoppedService) {
            try { $stoppedService.WaitForStatus("Stopped", [TimeSpan]::FromSeconds(15)) } catch { }
        }
        & sc.exe delete $serverName | Out-Null
    }

    if ($firewallCreated -or (Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue)) {
        Get-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue | Remove-NetFirewallRule -ErrorAction SilentlyContinue
    }

    if ($null -ne $certificate) {
        $thumbprint = $certificate.Thumbprint
        $certificate.Dispose()
        Remove-Item ("Cert:\LocalMachine\My\" + $thumbprint) -Force -ErrorAction SilentlyContinue
        Remove-Item ("Cert:\LocalMachine\Root\" + $thumbprint) -Force -ErrorAction SilentlyContinue
    }
    if (-not $dataRootExisted) {
        Remove-Item $dataRoot -Recurse -Force -ErrorAction SilentlyContinue
    }
    Remove-Item $root -Recurse -Force -ErrorAction SilentlyContinue
}
